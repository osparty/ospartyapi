package net.osparty.api.party.netty;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import net.osparty.api.service.AbuseOffenders;
import net.osparty.api.service.RateLimitConfig;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Ceilings on how fast a connection may talk and how often an address may connect.
 *
 * <p>There were none. The only limit anywhere on this socket was on advertisement reports, and the frame
 * loop itself would carry whatever a client sent it -- so one client could hold a room's lock busy, or a
 * script could open sockets in a loop, and nothing in the service would notice or say so.
 *
 * <p><b>It does not reject anything yet.</b> Every breach is counted and logged and the frame is handled as
 * before, because there is no measurement of what real traffic looks like: the numbers below are a guess,
 * and a guess that is enforced is a guess that disconnects players. Run it in this mode, read
 * {@code osparty.socket.ratelimit.*} off the dashboard, set the ceilings from what is actually there, and
 * then turn {@code app.socket.rate-limit.enforce} on. The call sites already do the right thing when it is:
 * they check {@link #enforcing()} rather than assuming.
 *
 * <p>Windows are fixed rather than sliding, which lets a burst spanning a boundary through at up to twice
 * the ceiling. That is the right trade here -- the cost is one map entry and two longs per connection, and
 * this has to run on every frame of every party in the process.
 */
public final class SocketRateLimiter {
	private static final Logger log = LoggerFactory.getLogger(SocketRateLimiter.class);

	/**
	 * The window each rate is measured over. Fixed rather than tunable: the ceilings (how many per window,
	 * and the concurrency cap) live in {@link RateLimitConfig} where they move without a redeploy.
	 */
	static final long FRAME_WINDOW_MS = 10_000;
	static final long CONNECT_WINDOW_MS = 60_000;

	/** Stop tracking addresses if something is cycling through them, rather than growing without bound. */
	private static final int MAX_TRACKED_ADDRESSES = 50_000;

	private final RateLimitConfig config;
	/** Per-address record of who breached, so the console can show whom to block. May be null. */
	private final AbuseOffenders offenders;
	private final Counter framesOverLimit;
	private final Counter connectsOverLimit;
	private final Counter concurrentOverLimit;
	private final Map<String, Window> frames = new ConcurrentHashMap<>();
	private final Map<String, Window> connects = new ConcurrentHashMap<>();
	/** Live connection count per address, for the concurrency ceiling. Entries self-remove at zero. */
	private final Map<String, java.util.concurrent.atomic.AtomicInteger> concurrent = new ConcurrentHashMap<>();

	public SocketRateLimiter(RateLimitConfig config, MeterRegistry meters) {
		this(config, meters, null);
	}

	public SocketRateLimiter(RateLimitConfig config, MeterRegistry meters, AbuseOffenders offenders) {
		this.config = config;
		this.offenders = offenders;
		this.framesOverLimit = Counter.builder("osparty.socket.ratelimit.frames")
			.description("Frames that exceeded the per-connection ceiling")
			.register(meters);
		this.connectsOverLimit = Counter.builder("osparty.socket.ratelimit.connects")
			.description("Connections that exceeded the per-address ceiling")
			.register(meters);
		this.concurrentOverLimit = Counter.builder("osparty.socket.ratelimit.concurrent")
			.description("Connections that exceeded the per-address concurrency ceiling")
			.register(meters);
	}

	/** Whether a breach should be acted on, rather than only recorded. */
	public boolean enforcing() {
		return config.enforce();
	}

	/** Whether this frame is within the ceiling. Counts and logs either way. */
	public boolean allowFrame(String sessionId) {
		return allowFrame(sessionId, null);
	}

	/**
	 * Whether this frame is within the ceiling. Counts and logs either way; a breach is also attributed to
	 * {@code address} for the offenders view (the ceiling itself is per session, not per address, so a client
	 * cannot dodge it by opening more sockets).
	 */
	public boolean allowFrame(String sessionId, String address) {
		if (sessionId == null) {
			return true;
		}
		if (within(frames, sessionId, FRAME_WINDOW_MS, config.framesPerWindow())) {
			return true;
		}
		framesOverLimit.increment();
		if (offenders != null) {
			offenders.record(address, AbuseOffenders.Breach.FRAME);
		}
		log.warn("Socket frame rate over ceiling: session={} limit={}/{}ms enforcing={}",
			sessionId, config.framesPerWindow(), FRAME_WINDOW_MS, config.enforce());
		return !config.enforce();
	}

	/** Whether this connection is within the per-address ceiling. Counts and logs either way. */
	public boolean allowConnect(String address) {
		if (address == null || connects.size() > MAX_TRACKED_ADDRESSES) {
			return true;
		}
		if (within(connects, address, CONNECT_WINDOW_MS, config.connectsPerWindow())) {
			return true;
		}
		connectsOverLimit.increment();
		if (offenders != null) {
			offenders.record(address, AbuseOffenders.Breach.CONNECT);
		}
		log.warn("Socket connect rate over ceiling: address={} limit={}/{}ms enforcing={}",
			address, config.connectsPerWindow(), CONNECT_WINDOW_MS, config.enforce());
		return !config.enforce();
	}

	/**
	 * Register a newly opened connection against its address and report whether it is within the concurrency
	 * ceiling. The connection is always counted, so {@link #deregisterConnection} must run on close even for
	 * one this refuses; in observe mode it returns true regardless.
	 */
	public boolean registerConnection(String address) {
		if (address == null) {
			return true;
		}
		int live = concurrent.compute(address, (key, count) -> {
			java.util.concurrent.atomic.AtomicInteger c =
				count == null ? new java.util.concurrent.atomic.AtomicInteger() : count;
			c.incrementAndGet();
			return c;
		}).get();
		int cap = config.maxConcurrentPerIp();
		if (live <= cap) {
			return true;
		}
		concurrentOverLimit.increment();
		if (offenders != null) {
			offenders.record(address, AbuseOffenders.Breach.CONCURRENT);
		}
		log.warn("Concurrent sockets over ceiling: address={} live={} limit={} enforcing={}",
			address, live, cap, config.enforce());
		return !config.enforce();
	}

	/** Release a connection's slot in the concurrency count. Balances {@link #registerConnection}. */
	public void deregisterConnection(String address) {
		if (address == null) {
			return;
		}
		concurrent.compute(address, (key, count) ->
			count == null || count.decrementAndGet() <= 0 ? null : count);
	}

	/** Forget a connection's frame budget. Called on close, or the map grows with every session ever seen. */
	public void forget(String sessionId) {
		if (sessionId != null) {
			frames.remove(sessionId);
		}
	}

	private static boolean within(Map<String, Window> windows, String key, long windowMs, int limit) {
		long now = System.currentTimeMillis();
		Window window = windows.computeIfAbsent(key, ignored -> new Window(now));
		synchronized (window) {
			if (now - window.startedAt.get() >= windowMs) {
				window.startedAt.set(now);
				window.count.set(0);
			}
			return window.count.incrementAndGet() <= limit;
		}
	}

	private static final class Window {
		final AtomicLong startedAt;
		final AtomicLong count = new AtomicLong();

		Window(long startedAt) {
			this.startedAt = new AtomicLong(startedAt);
		}
	}
}
