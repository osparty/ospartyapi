package net.osparty.api.web.ws;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import net.osparty.api.model.Advertisement;
import org.junit.jupiter.api.Test;

/**
 * The board must not put a party's Discord voice channel on the wire. The plugin learns its voice URL from
 * the live party's own state, never from a board ad, so `discordChannelId`/`discordInviteUrl` in a broadcast
 * frame only hand a private channel to every non-member watching the board. The projection strips them —
 * always on a fresh copy, so the stored ad keeps them for server-side rename/delete.
 */
class BoardWireProjectionTest {

	@Test
	void voiceChannelFieldsAreStrippedOnAFreshCopy() {
		Advertisement ad = new Advertisement();
		ad.setId("p1");
		ad.setHost("Zezima");
		ad.setDiscordChannelId("chan-123");
		ad.setDiscordInviteUrl("https://discord.gg/secret");

		Advertisement projected = BoardBroadcaster.withoutServerOnlyFields(ad);

		assertThat(projected.getDiscordChannelId()).isNull();
		assertThat(projected.getDiscordInviteUrl()).isNull();
		// Everything else survives the projection.
		assertThat(projected.getId()).isEqualTo("p1");
		assertThat(projected.getHost()).isEqualTo("Zezima");
		// The input is untouched: server-side voice rename/delete still has the channel id.
		assertThat(ad.getDiscordChannelId()).isEqualTo("chan-123");
		assertThat(ad.getDiscordInviteUrl()).isEqualTo("https://discord.gg/secret");
	}

	@Test
	void theListFormProjectsEveryAdAndHandlesEmpty() {
		Advertisement a = new Advertisement();
		a.setDiscordInviteUrl("https://discord.gg/a");
		Advertisement b = new Advertisement();
		b.setDiscordChannelId("chan-b");

		List<Advertisement> projected = BoardBroadcaster.withoutServerOnlyFields(List.of(a, b));

		assertThat(projected).allSatisfy(ad -> {
			assertThat(ad.getDiscordChannelId()).isNull();
			assertThat(ad.getDiscordInviteUrl()).isNull();
		});
		assertThat(BoardBroadcaster.withoutServerOnlyFields(List.<Advertisement>of())).isEmpty();
	}

	@Test
	void nullInIsNullOut() {
		assertThat(BoardBroadcaster.withoutServerOnlyFields((Advertisement) null)).isNull();
	}
}
