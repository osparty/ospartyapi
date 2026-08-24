package net.osparty.api.party;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.osparty.api.party.LivePartyRegistry.Publication;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The cluster-wide live-party view: rooms are node-affine, so a read concatenates every node's published
 * blob -- but only the fresh ones. A node that died stops republishing, and its blob must drop out rather
 * than keep showing parties that no longer exist.
 */
class LivePartyRegistryTest {
	private static final String HASH = "pv2:live";
	private final ObjectMapper mapper = new ObjectMapper();

	private LivePartyRegistry registry(PartyManager manager, StringRedisTemplate redis) {
		return new LivePartyRegistry(manager, new NodeIdentity("node-a", true), mapper, redis);
	}

	private static LiveParty party(String id, String host, String node, int members) {
		return new LiveParty(id, "cox", host, node, 5, members, members, 0, List.of(host),
			System.currentTimeMillis());
	}

	@Test
	void localViewSortsByMembersWhenThereIsNoRedis() {
		PartyManager manager = mock(PartyManager.class);
		when(manager.liveParties()).thenReturn(new ArrayList<>(List.of(
			party("a", "Small", "node-a", 2), party("b", "Big", "node-a", 4))));

		assertThat(registry(manager, null).all()).extracting(LiveParty::host).containsExactly("Big", "Small");
	}

	@Test
	@SuppressWarnings({ "unchecked", "rawtypes" })
	void mergesAcrossNodesAndDropsAStaleNode() throws Exception {
		StringRedisTemplate redis = mock(StringRedisTemplate.class);
		HashOperations hash = mock(HashOperations.class);
		when(redis.opsForHash()).thenReturn(hash);

		long now = System.currentTimeMillis();
		String fresh = mapper.writeValueAsString(new Publication(now, List.of(party("a", "Alice", "node-a", 3))));
		String stale = mapper.writeValueAsString(
			new Publication(now - 60_000L, List.of(party("z", "Ghost", "node-b", 5))));
		when(hash.entries(HASH)).thenReturn(Map.<Object, Object>of("node-a", fresh, "node-b", stale));

		List<LiveParty> out = registry(mock(PartyManager.class), redis).all();

		// node-b's blob is a minute old -> dropped, even though its party has more members.
		assertThat(out).extracting(LiveParty::host).containsExactly("Alice");
	}

	@Test
	void aRedisFailureFallsBackToTheLocalView() {
		StringRedisTemplate redis = mock(StringRedisTemplate.class);
		when(redis.opsForHash()).thenThrow(new RuntimeException("redis down"));
		PartyManager manager = mock(PartyManager.class);
		when(manager.liveParties()).thenReturn(new ArrayList<>(List.of(party("a", "Local", "node-a", 1))));

		assertThat(registry(manager, redis).all()).extracting(LiveParty::host).containsExactly("Local");
	}
}
