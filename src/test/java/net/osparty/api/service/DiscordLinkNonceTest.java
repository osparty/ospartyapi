package net.osparty.api.service;

import static org.assertj.core.api.Assertions.assertThat;

import net.osparty.api.service.DiscordLinkService.LinkNonce;
import org.junit.jupiter.api.Test;

/**
 * The link nonce carries whether the session that started the link had proved it owned the account. That
 * flag is what the callback stamps onto the row as {@code verified}, and only a verified link may later
 * settle a recovery -- so the flag must survive the round trip through Redis intact, and a link that proved
 * nothing must never come back as verified.
 */
class DiscordLinkNonceTest {

	@Test
	void theVerifiedFlagSurvivesTheRoundTrip() {
		assertThat(DiscordLinkService.decodeNonce(DiscordLinkService.encodeNonce(4242L, true)))
			.contains(new LinkNonce(4242L, true));
		assertThat(DiscordLinkService.decodeNonce(DiscordLinkService.encodeNonce(4242L, false)))
			.contains(new LinkNonce(4242L, false));
	}

	@Test
	void aNonceWrittenBeforeVerificationExistedDecodesAsUnverified() {
		// An in-flight link across a deploy stored only the account hash. It must fail closed -- unverified --
		// rather than be treated as proof of ownership it never carried.
		assertThat(DiscordLinkService.decodeNonce("4242")).contains(new LinkNonce(4242L, false));
	}

	@Test
	void garbageDecodesToNothing() {
		assertThat(DiscordLinkService.decodeNonce("not-a-number 1")).isEmpty();
		assertThat(DiscordLinkService.decodeNonce(null)).isEmpty();
	}
}
