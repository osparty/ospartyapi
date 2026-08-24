package net.osparty.api.service;

import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.lang.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The socket rate limiter's live settings: the enforce switch and the ceilings, held where they can be
 * changed without a redeploy.
 *
 * <p>The limiter's numbers are guesses until the metrics are in, and the switch that turns a guess into a
 * disconnect must not need a rollout to flip back. So the defaults come from {@code application.yml} at
 * boot, and a Redis hash overlays them cluster-wide: every replica re-reads it on a short interval, so a
 * change made once (by an operator, or the abuse console) converges everywhere within one tick. A field
 * absent from Redis keeps its boot default; a Redis outage keeps whatever is currently held. Reads are
 * plain volatile fields on the hot path -- the limiter asks this on every frame and connection.
 */
@Component
public class RateLimitConfig {
	private static final Logger log = LoggerFactory.getLogger(RateLimitConfig.class);

	private static final String HASH = "abuse:ratelimit";
	private static final String F_ENFORCE = "enforce";
	private static final String F_FRAMES = "framesPerWindow";
	private static final String F_CONNECTS = "connectsPerWindow";
	private static final String F_CONCURRENT = "maxConcurrentPerIp";

	private volatile boolean enforce;
	private volatile int framesPerWindow;
	private volatile int connectsPerWindow;
	private volatile int maxConcurrentPerIp;

	@Nullable
	private final StringRedisTemplate redis;

	public RateLimitConfig(
		@Value("${app.socket.rate-limit.enforce:false}") boolean enforce,
		@Value("${app.socket.rate-limit.frames-per-window:600}") int framesPerWindow,
		@Value("${app.socket.rate-limit.connects-per-window:60}") int connectsPerWindow,
		@Value("${app.socket.rate-limit.max-concurrent-per-ip:200}") int maxConcurrentPerIp,
		@Nullable StringRedisTemplate redis) {
		this.enforce = enforce;
		this.framesPerWindow = framesPerWindow;
		this.connectsPerWindow = connectsPerWindow;
		this.maxConcurrentPerIp = maxConcurrentPerIp;
		this.redis = redis;
		// Not read here: a Redis round trip at construction would slow startup (and fail noisily where Redis
		// is not up, e.g. tests). The first scheduled refresh applies the overlay shortly after boot.
	}

	public boolean enforce() {
		return enforce;
	}

	public int framesPerWindow() {
		return framesPerWindow;
	}

	public int connectsPerWindow() {
		return connectsPerWindow;
	}

	public int maxConcurrentPerIp() {
		return maxConcurrentPerIp;
	}

	public Snapshot snapshot() {
		return new Snapshot(enforce, framesPerWindow, connectsPerWindow, maxConcurrentPerIp);
	}

	/** The current settings, for the {@code /internal/abuse} state view and the abuse console. */
	public record Snapshot(boolean enforce, int framesPerWindow, int connectsPerWindow,
		int maxConcurrentPerIp) {
	}

	public void setEnforce(boolean value) {
		enforce = value;
		persist(F_ENFORCE, Boolean.toString(value));
		log.info("Rate-limit enforcement set to {}", value);
	}

	public void setFramesPerWindow(int value) {
		if (value > 0) {
			framesPerWindow = value;
			persist(F_FRAMES, Integer.toString(value));
		}
	}

	public void setConnectsPerWindow(int value) {
		if (value > 0) {
			connectsPerWindow = value;
			persist(F_CONNECTS, Integer.toString(value));
		}
	}

	public void setMaxConcurrentPerIp(int value) {
		if (value > 0) {
			maxConcurrentPerIp = value;
			persist(F_CONCURRENT, Integer.toString(value));
		}
	}

	/** Re-read the Redis overlay so a change made on any replica converges here. Absent fields are left. */
	@Scheduled(fixedDelayString = "${app.socket.rate-limit.refresh-ms:10000}")
	public void refresh() {
		if (redis == null) {
			return;
		}
		try {
			Map<Object, Object> h = redis.opsForHash().entries(HASH);
			if (h == null || h.isEmpty()) {
				return;
			}
			if (h.get(F_ENFORCE) != null) {
				enforce = Boolean.parseBoolean(h.get(F_ENFORCE).toString());
			}
			framesPerWindow = positiveOr(h.get(F_FRAMES), framesPerWindow);
			connectsPerWindow = positiveOr(h.get(F_CONNECTS), connectsPerWindow);
			maxConcurrentPerIp = positiveOr(h.get(F_CONCURRENT), maxConcurrentPerIp);
		}
		catch (Exception e) {
			// Keep whatever is currently held: a cache blip must not reset the ceilings an operator set.
			log.debug("Rate-limit config refresh failed, keeping current values: {}", e.toString());
		}
	}

	private static int positiveOr(Object raw, int current) {
		if (raw == null) {
			return current;
		}
		try {
			int parsed = Integer.parseInt(raw.toString());
			return parsed > 0 ? parsed : current;
		}
		catch (NumberFormatException e) {
			return current;
		}
	}

	private void persist(String field, String value) {
		if (redis == null) {
			return;
		}
		try {
			redis.opsForHash().put(HASH, field, value);
		}
		catch (Exception e) {
			// The local value already changed, so this replica enforces the new setting; the others pick it
			// up on their next refresh once Redis is back. Losing the write only means it does not spread now.
			log.warn("Rate-limit config persist of {} failed: {}", field, e.toString());
		}
	}
}
