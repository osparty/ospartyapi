package net.osparty.api.service;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

/** In-memory index for single-node runs and tests. {@link RedisPlayerIdIndex} is the multi-node one. */
@Component
@Profile("test")
public class LocalPlayerIdIndex implements PlayerIdIndex {
	private final Map<String, Long> hashes = new ConcurrentHashMap<>();

	@Override
	public void put(String playerId, long accountHash) {
		if (playerId != null && accountHash != 0) {
			hashes.put(playerId, accountHash);
		}
	}

	@Override
	public long get(String playerId) {
		if (playerId == null) {
			return 0;
		}
		Long hash = hashes.get(playerId);
		return hash == null ? 0 : hash;
	}
}
