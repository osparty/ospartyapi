package net.osparty.api.party;

import com.fasterxml.jackson.annotation.JsonProperty;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.lang.Nullable;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * The cluster-wide view of the live parties, so the moderation dashboard can see every room without asking
 * each pod in turn. A live party lives entirely on its owner node ({@link PartyRoom}); this is how the other
 * nodes -- and a read that landed on any one of them -- get to see it.
 *
 * <p><b>Publish-your-own, merge-on-read.</b> Each node writes only its own rooms, as one value in a Redis
 * hash keyed by node id, on a short timer. A read reads the whole hash and concatenates -- rooms are
 * node-affine, so no two nodes ever hold the same room and there is nothing to de-duplicate. No node writes
 * another's field, so there is no contention.
 *
 * <p><b>Staleness.</b> Each blob carries the time it was published. A node that dies stops republishing, so a
 * read drops (and clears) any blob older than {@link #STALE_MS} rather than showing a party that no longer
 * exists -- the whole-key TTL cannot do this on its own, because a live node refreshing the key would keep a
 * dead node's field alive with it. Fails soft: if Redis cannot answer, a read serves this node's own rooms.
 */
@Component
public class LivePartyRegistry {
	private static final Logger log = LoggerFactory.getLogger(LivePartyRegistry.class);

	private static final String HASH = "pv2:live";
	/** A node's blob is ignored (and swept) once it is this old, i.e. the node stopped publishing. */
	private static final long STALE_MS = 20_000L;
	/** Whole-key backstop so a fully-idle cluster's key eventually disappears. */
	private static final Duration KEY_TTL = Duration.ofMinutes(10);

	private final PartyManager manager;
	private final String nodeId;
	private final ObjectMapper mapper;
	@Nullable
	private final StringRedisTemplate redis;

	public LivePartyRegistry(PartyManager manager, NodeIdentity node, ObjectMapper mapper,
		@Nullable StringRedisTemplate redis) {
		this.manager = manager;
		this.nodeId = node.nodeId();
		this.mapper = mapper;
		this.redis = redis;
	}

	/** Every live party across the cluster, most-populated first. For {@code /internal/parties}. */
	public List<LiveParty> all() {
		if (redis == null) {
			return sorted(manager.liveParties());
		}
		try {
			Map<Object, Object> nodes = redis.opsForHash().entries(HASH);
			if (nodes == null || nodes.isEmpty()) {
				return List.of();
			}
			long cutoff = System.currentTimeMillis() - STALE_MS;
			List<LiveParty> out = new ArrayList<>();
			List<Object> stale = new ArrayList<>();
			for (Map.Entry<Object, Object> entry : nodes.entrySet()) {
				Publication pub = mapper.readValue(entry.getValue().toString(), Publication.class);
				if (pub.at() < cutoff) {
					stale.add(entry.getKey());
					continue;
				}
				if (pub.parties() != null) {
					out.addAll(pub.parties());
				}
			}
			if (!stale.isEmpty()) {
				redis.opsForHash().delete(HASH, stale.toArray());
			}
			return sorted(out);
		}
		catch (Exception e) {
			// A cache blip must not blank the dashboard: serve what this node holds rather than erroring.
			log.debug("Live-party read failed, serving local view: {}", e.toString());
			return sorted(manager.liveParties());
		}
	}

	/** Publish this node's live rooms so other nodes' reads include them. */
	@Scheduled(fixedDelayString = "${app.party.live-registry.flush-ms:5000}")
	public void flush() {
		if (redis == null) {
			return;
		}
		try {
			List<LiveParty> mine = manager.liveParties();
			if (mine.isEmpty()) {
				// Nothing here now: stop advertising a stale blob rather than let a read sweep it later.
				redis.opsForHash().delete(HASH, nodeId);
				return;
			}
			redis.opsForHash().put(HASH, nodeId,
				mapper.writeValueAsString(new Publication(System.currentTimeMillis(), mine)));
			redis.expire(HASH, KEY_TTL);
		}
		catch (Exception e) {
			log.debug("Live-party flush failed: {}", e.toString());
		}
	}

	private static List<LiveParty> sorted(List<LiveParty> in) {
		in.sort(Comparator.comparingInt(LiveParty::members).reversed()
			.thenComparing(Comparator.comparingLong(LiveParty::since)));
		return in;
	}

	/** One node's published blob: its rooms and when it wrote them, so a read can drop a dead node's. */
	public record Publication(@JsonProperty("at") long at, @JsonProperty("parties") List<LiveParty> parties) {
	}
}
