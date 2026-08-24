package net.osparty.api.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Map;
import net.osparty.api.party.NodeIdentity;
import net.osparty.api.service.AbuseOffenders.Breach;
import net.osparty.api.service.AbuseOffenders.Offender;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.HashOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

/**
 * The recent-offenders tally: what the abuse console reads to see whom to block. Two things matter here that
 * the limiter test does not cover -- that a breach is attributed to an address and totalled worst-first, and
 * that a read merges every node's view (this is cluster-wide) while dropping what has aged out.
 */
class AbuseOffendersTest {
	private static final String HASH = "abuse:offenders";
	private final ObjectMapper mapper = new ObjectMapper();

	private AbuseOffenders offenders(StringRedisTemplate redis) {
		return new AbuseOffenders(new NodeIdentity("node-a", true), mapper, redis);
	}

	@Test
	void localViewCountsPerAddressWorstFirstAndIgnoresBlank() {
		AbuseOffenders o = offenders(null);
		o.record("1.1.1.1", Breach.FRAME);
		o.record("1.1.1.1", Breach.FRAME);
		o.record("2.2.2.2", Breach.CONNECT);
		o.record(null, Breach.FRAME);
		o.record("   ", Breach.CONCURRENT);

		List<Offender> recent = o.recent();
		// Worst first: two frame breaches outrank one connect breach; the blank/null addresses were dropped.
		assertThat(recent).extracting(Offender::ip).containsExactly("1.1.1.1", "2.2.2.2");
		assertThat(recent.get(0).frames()).isEqualTo(2);
		assertThat(recent.get(0).total()).isEqualTo(2);
		assertThat(recent.get(1).connects()).isEqualTo(1);
	}

	@Test
	@SuppressWarnings({ "unchecked", "rawtypes" })
	void mergesRecentAcrossNodesAndDropsStale() throws Exception {
		StringRedisTemplate redis = mock(StringRedisTemplate.class);
		HashOperations hash = mock(HashOperations.class);
		when(redis.opsForHash()).thenReturn(hash);

		long now = System.currentTimeMillis();
		long stale = now - (16 * 60_000L); // older than the 15-minute recent window
		String nodeA = mapper.writeValueAsString(List.of(new Offender("1.1.1.1", 10, 0, 0, now)));
		String nodeB = mapper.writeValueAsString(List.of(
			new Offender("1.1.1.1", 0, 0, 5, now),
			new Offender("2.2.2.2", 3, 0, 0, stale)));
		when(hash.entries(HASH)).thenReturn(Map.<Object, Object>of("node-a", nodeA, "node-b", nodeB));

		List<Offender> recent = offenders(redis).recent();
		// The two nodes' counts for 1.1.1.1 are summed; 2.2.2.2 aged out and is not shown.
		assertThat(recent).extracting(Offender::ip).containsExactly("1.1.1.1");
		Offender merged = recent.get(0);
		assertThat(merged.frames()).isEqualTo(10);
		assertThat(merged.concurrent()).isEqualTo(5);
		assertThat(merged.total()).isEqualTo(15);
	}

	@Test
	void aRedisFailureFallsBackToTheLocalView() {
		StringRedisTemplate redis = mock(StringRedisTemplate.class);
		when(redis.opsForHash()).thenThrow(new RuntimeException("redis down"));

		AbuseOffenders o = offenders(redis);
		o.record("9.9.9.9", Breach.FRAME);

		// A cache blip must not blank the view: it serves what this node has seen rather than erroring.
		assertThat(o.recent()).extracting(Offender::ip).containsExactly("9.9.9.9");
	}
}
