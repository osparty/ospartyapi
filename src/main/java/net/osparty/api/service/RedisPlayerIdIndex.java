package net.osparty.api.service;

import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Cluster-wide {@link PlayerIdIndex}: one {@code pid:{playerId}} key per account seen, holding its hash.
 *
 * <p>A room lives on one node but the board its host heartbeats to may be served by another, so the node
 * resolving a member's id is not necessarily the node that seated that member. Redis is where they meet.
 * The TTL is long because an entry only needs refreshing when its account connects, which the live party
 * layer does on every hello, host and join.
 *
 * <p>Reads are cached locally: the same handful of members is resolved on every heartbeat of every hosted
 * ad, and the answer never changes for a given id. Misses are not cached, since an id unknown now is
 * usually one whose account is mid-connect and known a moment later.
 *
 * <p>Failure is open in the harmless direction. An index that cannot answer means a member with no hash
 * behind it -- no badge, no voice access -- until the next heartbeat can resolve it; it never means a
 * wrong hash.
 */
@Component
@Profile("!test")
public class RedisPlayerIdIndex implements PlayerIdIndex {
	private static final Logger log = LoggerFactory.getLogger(RedisPlayerIdIndex.class);

	private static final String PREFIX = "pid:";
	private static final Duration TTL = Duration.ofDays(30);
	/** Well above any real population per node; the cache is dropped wholesale rather than evicted. */
	private static final int CACHE_LIMIT = 100_000;

	private final StringRedisTemplate redis;
	private final Map<String, Long> cache = new ConcurrentHashMap<>();

	public RedisPlayerIdIndex(StringRedisTemplate redis) {
		this.redis = redis;
	}

	@Override
	public void put(String playerId, long accountHash) {
		if (playerId == null || accountHash == 0) {
			return;
		}
		if (cache.size() >= CACHE_LIMIT) {
			cache.clear();
		}
		cache.put(playerId, accountHash);
		try {
			redis.opsForValue().set(PREFIX + playerId, Long.toString(accountHash), TTL);
		}
		catch (RuntimeException e) {
			log.warn("Player id index write failed for {}: {}", playerId, e.toString());
		}
	}

	@Override
	public long get(String playerId) {
		if (playerId == null) {
			return 0;
		}
		Long cached = cache.get(playerId);
		if (cached != null) {
			return cached;
		}
		try {
			String value = redis.opsForValue().get(PREFIX + playerId);
			if (value == null) {
				return 0;
			}
			long hash = Long.parseLong(value);
			if (hash != 0) {
				if (cache.size() >= CACHE_LIMIT) {
					cache.clear();
				}
				cache.put(playerId, hash);
			}
			return hash;
		}
		catch (RuntimeException e) {
			log.warn("Player id index lookup failed for {}: {}", playerId, e.toString());
			return 0;
		}
	}
}
