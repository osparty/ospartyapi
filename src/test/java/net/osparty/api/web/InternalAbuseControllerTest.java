package net.osparty.api.web;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.ObjectMapper;
import net.osparty.api.party.NodeIdentity;
import net.osparty.api.service.AbuseBlocklist.Kind;
import net.osparty.api.service.AbuseOffenders;
import net.osparty.api.service.LocalAbuseBlocklist;
import net.osparty.api.service.RateLimitConfig;
import net.osparty.api.web.InternalAbuseController.BlockRequest;
import net.osparty.api.web.InternalAbuseController.RateLimitUpdate;
import net.osparty.api.web.InternalAbuseController.UnblockRequest;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

/**
 * The abuse endpoint's own logic: it validates the request, converts a TTL, and delegates. Auth is
 * {@code InternalTokenFilter}'s job and covered separately.
 */
class InternalAbuseControllerTest {
	private final LocalAbuseBlocklist blocklist = new LocalAbuseBlocklist();
	private final RateLimitConfig rateLimits = new RateLimitConfig(false, 600, 60, 200, null);
	private final AbuseOffenders offenders =
		new AbuseOffenders(new NodeIdentity("test-node", true), new ObjectMapper(), null);
	private final InternalAbuseController controller =
		new InternalAbuseController(blocklist, rateLimits, offenders);

	@Test
	void blockThenUnblockFlowsThroughToTheBlocklist() {
		controller.block(new BlockRequest(Kind.IP, "1.2.3.4", "spam", "mod:a", 3600L));
		assertThat(blocklist.isIpBlocked("1.2.3.4")).isTrue();
		assertThat(blocklist.list()).singleElement()
			.satisfies(e -> assertThat(e.expiresAt()).isNotNull());

		controller.unblock(new UnblockRequest(Kind.IP, "1.2.3.4"));
		assertThat(blocklist.isIpBlocked("1.2.3.4")).isFalse();
	}

	@Test
	void aMissingKindOrValueIsRejected() {
		assertThat(controller.block(new BlockRequest(null, "1.2.3.4", null, null, null))
			.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
		assertThat(controller.block(new BlockRequest(Kind.IP, "  ", null, null, null))
			.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
		assertThat(blocklist.list()).isEmpty();
	}

	@Test
	void aNonPositiveTtlMeansNoExpiry() {
		controller.block(new BlockRequest(Kind.ACCOUNT, "4242", null, "mod:b", null));
		controller.block(new BlockRequest(Kind.ACCOUNT, "777", null, "mod:b", 0L));

		assertThat(blocklist.list()).allSatisfy(e -> assertThat(e.expiresAt()).isNull());
	}

	@Test
	void stateReturnsTheCurrentBlocksAndRateLimits() {
		controller.block(new BlockRequest(Kind.IP, "9.9.9.9", "flood", "mod:a", null));

		InternalAbuseController.State state = controller.state().getBody();
		assertThat(state).isNotNull();
		assertThat(state.blocks()).singleElement()
			.satisfies(e -> assertThat(e.value()).isEqualTo("9.9.9.9"));
		assertThat(state.rateLimits().enforce()).isFalse();
		// No breaches recorded, so the offenders view is present but empty rather than absent.
		assertThat(state.offenders()).isEmpty();
	}

	@Test
	void aPartialRateLimitUpdateChangesOnlyTheFieldsGiven() {
		// Flip enforcement on and tighten the concurrency cap; leave the windows untouched.
		controller.setRateLimits(new RateLimitUpdate(true, null, null, 50));

		assertThat(rateLimits.enforce()).isTrue();
		assertThat(rateLimits.maxConcurrentPerIp()).isEqualTo(50);
		assertThat(rateLimits.framesPerWindow()).isEqualTo(600);
		assertThat(rateLimits.connectsPerWindow()).isEqualTo(60);
	}

	@Test
	void aNonPositiveCeilingIsIgnored() {
		controller.setRateLimits(new RateLimitUpdate(null, 0, -5, null));

		assertThat(rateLimits.framesPerWindow()).isEqualTo(600);
		assertThat(rateLimits.connectsPerWindow()).isEqualTo(60);
	}
}
