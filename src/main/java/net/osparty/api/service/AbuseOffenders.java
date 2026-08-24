package net.osparty.api.service;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.osparty.api.party.NodeIdentity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.lang.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The addresses the rate limiter has seen breach a ceiling recently, so the abuse console can show <em>who</em>
 * to act on rather than only letting an operator block an address they already know. Without this the only
 * record of a breach is a Micrometer counter (an aggregate, no address) and a WARN log line, so finding an
 * offender means grepping pod logs.
 *
 * <p><b>Cluster-wide, but off the hot path.</b> The limiter calls {@link #record} on every breach, so that
 * has to be a plain in-memory increment -- a Redis round trip per breach would add I/O at exactly the moment
 * a client is flooding. Each node keeps its own recent tally and, on a timer, publishes it as one value into
 * a Redis hash keyed by node id; a read merges every node's value. No node writes another's field, so there
 * is no cross-node contention, and a dead node's field ages out because its offenders fall outside the recent
 * window and it stops republishing.
 *
 * <p><b>Recent, and bounded.</b> An entry drops out {@link #RECENT_WINDOW_MS} after its last breach, so the
 * view is who is active now rather than everyone ever seen; the local map is capped so a client cycling
 * through addresses cannot grow it without bound. Fails soft: if Redis cannot answer, a read serves this
 * node's own view rather than erroring, the same fail-open stance the blocklist takes.
 */
@Component
public class AbuseOffenders {
	private static final Logger log = LoggerFactory.getLogger(AbuseOffenders.class);

	private static final String HASH = "abuse:offenders";
	/** An address stays listed this long after its last breach. Past it, it is no longer "recent". */
	private static final long RECENT_WINDOW_MS = 15 * 60_000L;
	/** Cap on addresses tracked per node, so cycling through addresses cannot grow the map without bound. */
	private static final int MAX_TRACKED = 2_000;
	/** Cap on what a read returns, worst offenders first: the console shows a shortlist, not a phone book. */
	private static final int MAX_LISTED = 100;

	private static final TypeReference<List<Offender>> OFFENDER_LIST = new TypeReference<>() {
	};

	/** Which ceiling a breach was against. */
	public enum Breach {
		FRAME,
		CONNECT,
		CONCURRENT
	}

	private final String nodeId;
	private final ObjectMapper mapper;
	@Nullable
	private final StringRedisTemplate redis;
	private final Map<String, Acc> local = new ConcurrentHashMap<>();

	public AbuseOffenders(NodeIdentity node, ObjectMapper mapper, @Nullable StringRedisTemplate redis) {
		this.nodeId = node.nodeId();
		this.mapper = mapper;
		this.redis = redis;
	}

	/** Note that {@code ip} breached {@code breach}. A plain in-memory increment: called on the frame path. */
	public void record(String ip, Breach breach) {
		if (ip == null || ip.isBlank()) {
			return;
		}
		Acc acc = local.get(ip);
		if (acc == null) {
			// Over the cap, stop taking on new addresses rather than grow without bound; the ones already
			// tracked keep counting. A read still shows the worst of what is tracked.
			if (local.size() >= MAX_TRACKED) {
				return;
			}
			acc = local.computeIfAbsent(ip, key -> new Acc());
		}
		switch (breach) {
			case FRAME -> acc.frames.increment();
			case CONNECT -> acc.connects.increment();
			case CONCURRENT -> acc.concurrent.increment();
		}
		acc.lastSeen = System.currentTimeMillis();
	}

	/** The recent offenders across every node, worst first. For the {@code /internal/abuse} state view. */
	public List<Offender> recent() {
		if (redis == null) {
			return topListed(snapshotLocal());
		}
		try {
			Map<Object, Object> nodes = redis.opsForHash().entries(HASH);
			if (nodes == null || nodes.isEmpty()) {
				return List.of();
			}
			long cutoff = System.currentTimeMillis() - RECENT_WINDOW_MS;
			Map<String, long[]> merged = new HashMap<>();
			for (Object value : nodes.values()) {
				for (Offender offender : mapper.readValue(value.toString(), OFFENDER_LIST)) {
					if (offender.lastSeenEpochMs() < cutoff) {
						continue;
					}
					long[] agg = merged.computeIfAbsent(offender.ip(), key -> new long[4]);
					agg[0] += offender.frames();
					agg[1] += offender.connects();
					agg[2] += offender.concurrent();
					agg[3] = Math.max(agg[3], offender.lastSeenEpochMs());
				}
			}
			List<Offender> out = new ArrayList<>(merged.size());
			merged.forEach((ip, a) -> out.add(new Offender(ip, a[0], a[1], a[2], a[3])));
			return topListed(out);
		}
		catch (Exception e) {
			// A cache blip must not blank the console: serve what this node has seen rather than erroring.
			log.debug("Offenders read failed, serving local view: {}", e.toString());
			return topListed(snapshotLocal());
		}
	}

	/** Publish this node's recent tally so other nodes' reads include it, and drop what has aged out. */
	@Scheduled(fixedDelayString = "${app.abuse.offenders.flush-ms:10000}")
	public void flush() {
		pruneLocal();
		if (redis == null) {
			return;
		}
		try {
			List<Offender> mine = snapshotLocal();
			if (mine.isEmpty()) {
				// Nothing recent here: stop advertising a stale blob rather than leave the last one standing.
				redis.opsForHash().delete(HASH, nodeId);
				return;
			}
			redis.opsForHash().put(HASH, nodeId, mapper.writeValueAsString(mine));
			// Whole-key backstop: if every node stops publishing, the hash disappears on its own.
			redis.expire(HASH, Duration.ofMillis(RECENT_WINDOW_MS * 2));
		}
		catch (Exception e) {
			log.debug("Offenders flush failed: {}", e.toString());
		}
	}

	private List<Offender> snapshotLocal() {
		long cutoff = System.currentTimeMillis() - RECENT_WINDOW_MS;
		List<Offender> out = new ArrayList<>();
		local.forEach((ip, acc) -> {
			if (acc.lastSeen >= cutoff) {
				out.add(new Offender(ip, acc.frames.sum(), acc.connects.sum(), acc.concurrent.sum(), acc.lastSeen));
			}
		});
		return out;
	}

	private void pruneLocal() {
		long cutoff = System.currentTimeMillis() - RECENT_WINDOW_MS;
		local.entrySet().removeIf(e -> e.getValue().lastSeen < cutoff);
	}

	private static List<Offender> topListed(List<Offender> in) {
		in.sort(Comparator.comparingLong(Offender::total).reversed()
			.thenComparing(Comparator.comparingLong(Offender::lastSeenEpochMs).reversed()));
		return in.size() > MAX_LISTED ? new ArrayList<>(in.subList(0, MAX_LISTED)) : in;
	}

	/** Mutable per-address tally. {@link LongAdder} because these are incremented on the frame path. */
	private static final class Acc {
		final LongAdder frames = new LongAdder();
		final LongAdder connects = new LongAdder();
		final LongAdder concurrent = new LongAdder();
		volatile long lastSeen;
	}

	/**
	 * One recent offender: an address and how many of each kind of breach it is responsible for. The
	 * {@link JsonProperty} names pin the wire form so it round-trips through Redis regardless of how the
	 * compiler kept parameter names. {@code total} is derived and {@link JsonIgnore}d, so the blob carries
	 * only the stored fields and reads back cleanly under any Jackson configuration; the console re-derives it.
	 */
	public record Offender(
		@JsonProperty("ip") String ip,
		@JsonProperty("frames") long frames,
		@JsonProperty("connects") long connects,
		@JsonProperty("concurrent") long concurrent,
		@JsonProperty("lastSeenEpochMs") long lastSeenEpochMs) {

		@JsonIgnore
		public long total() {
			return frames + connects + concurrent;
		}
	}
}
