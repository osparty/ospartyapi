package net.osparty.api.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.osparty.api.model.Member;
import net.osparty.api.model.Advertisement;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

@Service
public class DiscordBadgeService {
	public static final List<String> CANONICAL_BADGES =
		List.of("developer", "content_creator", "beta_tester", "backer");

	private static final Logger log = LoggerFactory.getLogger(DiscordBadgeService.class);
	private static final String BADGE_KEY = "discordlink:badges:";
	private static final String HIDDEN_KEY = "discordlink:badgeshidden:";
	private static final TypeReference<List<String>> STRING_LIST = new TypeReference<>() {
	};

	private final StringRedisTemplate redis;
	private final ObjectMapper mapper;
	private final DiscordLinkService links;
	private final net.osparty.api.repository.DiscordLinkRepository repository;

	public DiscordBadgeService(StringRedisTemplate redis, ObjectMapper mapper, DiscordLinkService links,
		net.osparty.api.repository.DiscordLinkRepository repository) {
		this.redis = redis;
		this.mapper = mapper;
		this.links = links;
		this.repository = repository;
	}

	/**
	 * Records whether an account hides its role badges.
	 *
	 * <p>Postgres-authoritative with a Redis mirror, like the links themselves: this is a privacy
	 * preference a user set deliberately, so losing it silently re-exposes badges they chose to
	 * hide. That is a privacy regression, not a cache miss.
	 */
	public void setBadgesHidden(long accountHash, boolean hidden) {
		repository.setBadgesHidden(accountHash, hidden);
		try {
			if (hidden) {
				redis.opsForValue().set(HIDDEN_KEY + accountHash, "1");
			}
			else {
				redis.delete(HIDDEN_KEY + accountHash);
			}
		}
		catch (Exception e) {
			log.debug("Failed to mirror badge visibility for {}: {}", accountHash, e.toString());
		}
	}

	public boolean isBadgesHidden(long accountHash) {
		return repository.isBadgesHidden(accountHash);
	}

	/** Bulk mirror write, used to warm Redis from Postgres at startup. */
	public void mirrorHidden(List<Long> accountHashes) {
		for (Long accountHash : accountHashes) {
			try {
				redis.opsForValue().set(HIDDEN_KEY + accountHash, "1");
			}
			catch (Exception e) {
				log.debug("Failed to mirror badge visibility for {}: {}", accountHash, e.toString());
			}
		}
	}

	public void setBadges(String discordId, List<String> badges) {
		List<String> canonical = sanitize(badges);
		if (canonical.isEmpty()) {
			redis.delete(BADGE_KEY + discordId);
			return;
		}
		try {
			redis.opsForValue().set(BADGE_KEY + discordId, mapper.writeValueAsString(canonical));
		}
		catch (Exception e) {
			throw new IllegalStateException("Failed to serialise badges", e);
		}
	}

	/**
	 * Replaces the complete badge projection: anyone absent from the map is cleared.
	 *
	 * <p>Badges intentionally stay in Redis and are never persisted. They are a projection of
	 * Discord role state, Discord is the source of truth, and the bot rebuilds them wholesale on
	 * every restart — a second durable copy would buy no durability and turn this sweep into a
	 * transaction over an unbounded table.
	 *
	 * <p>Enumerates with SCAN rather than KEYS: KEYS blocks the single-threaded Redis server for the
	 * length of a full keyspace walk, and this keyspace also holds every live party.
	 */
	public void replaceAll(Map<String, List<String>> badgesByDiscordId) {
		try (org.springframework.data.redis.core.Cursor<String> cursor = redis.scan(
			org.springframework.data.redis.core.ScanOptions.scanOptions()
				.match(BADGE_KEY + "*").count(500).build())) {
			while (cursor.hasNext()) {
				String key = cursor.next();
				String discordId = key.substring(BADGE_KEY.length());
				if (!badgesByDiscordId.containsKey(discordId)) {
					redis.delete(key);
				}
			}
		}
		badgesByDiscordId.forEach(this::setBadges);
	}

	public List<Advertisement> enrichAds(List<Advertisement> ads) {
		Set<Long> hashes = new HashSet<>();
		for (Advertisement ad : ads) {
			if (ad.getMembers() == null) {
				continue;
			}
			for (Member member : ad.getMembers()) {
				if (member.getAccountHash() != 0) {
					hashes.add(member.getAccountHash());
				}
			}
		}
		if (hashes.isEmpty()) {
			return ads;
		}
		Map<Long, List<String>> badgesByHash;
		try {
			badgesByHash = badgesForAccountHashes(hashes);
		}
		catch (Exception e) {
			log.debug("Badge lookup failed; broadcasting without badges: {}", e.toString());
			return ads;
		}
		if (badgesByHash.isEmpty()) {
			return ads;
		}
		List<Advertisement> out = new ArrayList<>(ads.size());
		for (Advertisement ad : ads) {
			out.add(enrich(ad, badgesByHash));
		}
		return out;
	}

	private Map<Long, List<String>> badgesForAccountHashes(Collection<Long> accountHashes) {
		Map<Long, String> discordIds = links.discordIdsForAccountHashes(accountHashes);
		if (discordIds.isEmpty()) {
			return Map.of();
		}
		List<String> ids = new ArrayList<>(new HashSet<>(discordIds.values()));
		List<String> keys = new ArrayList<>(ids.size());
		for (String id : ids) {
			keys.add(BADGE_KEY + id);
		}
		List<String> values = redis.opsForValue().multiGet(keys);
		if (values == null) {
			return Map.of();
		}
		Map<String, List<String>> byDiscordId = new HashMap<>();
		for (int i = 0; i < values.size(); i++) {
			String json = values.get(i);
			if (json == null) {
				continue;
			}
			try {
				List<String> badges = sanitize(mapper.readValue(json, STRING_LIST));
				if (!badges.isEmpty()) {
					byDiscordId.put(ids.get(i), badges);
				}
			}
			catch (Exception ignored) {
			}
		}
		Map<Long, List<String>> out = new HashMap<>();
		discordIds.forEach((hash, id) -> {
			List<String> badges = byDiscordId.get(id);
			if (badges != null) {
				out.put(hash, badges);
			}
		});
		stripHidden(out);
		return out;
	}

	private void stripHidden(Map<Long, List<String>> badgesByHash) {
		if (badgesByHash.isEmpty()) {
			return;
		}
		List<Long> hashes = new ArrayList<>(badgesByHash.keySet());
		List<String> keys = new ArrayList<>(hashes.size());
		for (Long hash : hashes) {
			keys.add(HIDDEN_KEY + hash);
		}
		List<String> flags = redis.opsForValue().multiGet(keys);
		if (flags == null) {
			return;
		}
		for (int i = 0; i < flags.size(); i++) {
			if (flags.get(i) != null) {
				badgesByHash.remove(hashes.get(i));
			}
		}
	}

	private static Advertisement enrich(Advertisement ad, Map<Long, List<String>> badgesByHash) {
		List<Member> members = ad.getMembers();
		if (members == null || members.isEmpty()) {
			return ad;
		}
		boolean any = false;
		for (Member member : members) {
			if (badgesByHash.containsKey(member.getAccountHash())) {
				any = true;
				break;
			}
		}
		if (!any) {
			return ad;
		}
		List<Member> enriched = new ArrayList<>(members.size());
		for (Member member : members) {
			enriched.add(new Member(member.getName(), member.getAccountHash(),
				badgesByHash.get(member.getAccountHash()), member.getPlayerId()));
		}
		Advertisement copy = Advertisement.copyOf(ad);
		copy.setMembers(enriched);
		return copy;
	}

	private static List<String> sanitize(List<String> badges) {
		if (badges == null || badges.isEmpty()) {
			return List.of();
		}
		List<String> canonical = new ArrayList<>(CANONICAL_BADGES.size());
		for (String badge : CANONICAL_BADGES) {
			if (badges.contains(badge)) {
				canonical.add(badge);
			}
		}
		return canonical;
	}
}
