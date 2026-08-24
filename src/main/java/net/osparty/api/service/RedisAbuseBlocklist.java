package net.osparty.api.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * The cluster-wide blocklist, in Redis so a block set on one replica refuses connections on all of them.
 *
 * <p>{@link #isBlocked} is a single {@code EXISTS} on the hot connection path and fails open on any Redis
 * error; Redis' own key TTL retires a timed block, so nothing has to sweep. {@link #list} scans, which is
 * fine for the handful of entries a human maintains and for a console that reads it a few times a minute.
 */
@Component
@Profile("!test")
public class RedisAbuseBlocklist implements AbuseBlocklist {
	private static final Logger log = LoggerFactory.getLogger(RedisAbuseBlocklist.class);

	private static final String PREFIX = "abuse:block:";
	/** A ceiling on a scan, so a runaway key space cannot turn the state view into an unbounded read. */
	private static final int MAX_LISTED = 1000;

	private final StringRedisTemplate redis;
	private final ObjectMapper mapper;

	public RedisAbuseBlocklist(StringRedisTemplate redis, ObjectMapper mapper) {
		this.redis = redis;
		this.mapper = mapper;
	}

	/** Epoch-millis form stored in Redis, so a block survives whatever the shared mapper does with Instants. */
	private record Stored(String kind, String value, String reason, String actor, long blockedAtMs,
		Long expiresAtMs) {
	}

	private static String key(Kind kind, String value) {
		return PREFIX + kind.name() + ':' + value;
	}

	@Override
	public void block(Kind kind, String value, String reason, String actor, Duration ttl) {
		if (value == null || value.isBlank()) {
			return;
		}
		Instant now = Instant.now();
		boolean permanent = ttl == null || ttl.isZero() || ttl.isNegative();
		Stored stored = new Stored(kind.name(), value, reason, actor, now.toEpochMilli(),
			permanent ? null : now.plus(ttl).toEpochMilli());
		try {
			String json = mapper.writeValueAsString(stored);
			if (permanent) {
				redis.opsForValue().set(key(kind, value), json);
			}
			else {
				redis.opsForValue().set(key(kind, value), json, ttl);
			}
		}
		catch (Exception e) {
			log.warn("Failed to write block for {} {}: {}", kind, value, e.toString());
		}
	}

	@Override
	public void unblock(Kind kind, String value) {
		if (value == null || value.isBlank()) {
			return;
		}
		try {
			redis.delete(key(kind, value));
		}
		catch (Exception e) {
			log.warn("Failed to lift block for {} {}: {}", kind, value, e.toString());
		}
	}

	@Override
	public boolean isBlocked(Kind kind, String value) {
		if (value == null || value.isBlank()) {
			return false;
		}
		try {
			return Boolean.TRUE.equals(redis.hasKey(key(kind, value)));
		}
		catch (Exception e) {
			// Fail open: a Redis blip must not disconnect the userbase over a handful of targeted blocks.
			log.debug("Blocklist lookup failed, treating as not blocked: {}", e.toString());
			return false;
		}
	}

	@Override
	public List<Entry> list() {
		List<Entry> out = new ArrayList<>();
		try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions().match(PREFIX + "*").count(200).build())) {
			while (cursor.hasNext() && out.size() < MAX_LISTED) {
				String json = redis.opsForValue().get(cursor.next());
				if (json == null) {
					continue;
				}
				try {
					Stored s = mapper.readValue(json, Stored.class);
					out.add(new Entry(Kind.valueOf(s.kind()), s.value(), s.reason(), s.actor(),
						Instant.ofEpochMilli(s.blockedAtMs()),
						s.expiresAtMs() == null ? null : Instant.ofEpochMilli(s.expiresAtMs())));
				}
				catch (Exception ignored) {
					// A malformed or foreign key under the prefix is not worth failing the whole listing.
				}
			}
		}
		catch (Exception e) {
			log.warn("Failed to list blocks: {}", e.toString());
		}
		return out;
	}
}
