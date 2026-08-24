package net.osparty.api.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import net.osparty.api.service.AbuseBlocklist.Kind;
import org.junit.jupiter.api.Test;

/** The in-memory blocklist's contract: block, unblock, expiry, and the IP/account helpers. */
class LocalAbuseBlocklistTest {
	private final LocalAbuseBlocklist blocklist = new LocalAbuseBlocklist();

	@Test
	void aBlockedIpIsBlockedUntilLifted() {
		blocklist.block(Kind.IP, "1.2.3.4", "spamming reports", "mod:zezima", null);

		assertThat(blocklist.isIpBlocked("1.2.3.4")).isTrue();
		assertThat(blocklist.isIpBlocked("5.6.7.8")).isFalse();

		blocklist.unblock(Kind.IP, "1.2.3.4");
		assertThat(blocklist.isIpBlocked("1.2.3.4")).isFalse();
	}

	@Test
	void anAccountBlockUsesTheAccountHelper() {
		blocklist.block(Kind.ACCOUNT, Long.toString(4242L), null, null, null);

		assertThat(blocklist.isAccountBlocked(4242L)).isTrue();
		assertThat(blocklist.isAccountBlocked(9999L)).isFalse();
		// The two kinds share a value space only by coincidence: an IP "4242" is a different key.
		assertThat(blocklist.isIpBlocked("4242")).isFalse();
	}

	@Test
	void aTimedBlockStopsBitingOnceItExpires() throws Exception {
		blocklist.block(Kind.IP, "1.2.3.4", "brief", null, Duration.ofMillis(20));
		assertThat(blocklist.isIpBlocked("1.2.3.4")).isTrue();

		Thread.sleep(40);

		assertThat(blocklist.isIpBlocked("1.2.3.4")).isFalse();
		assertThat(blocklist.list()).isEmpty();
	}

	@Test
	void listReportsTheActiveBlocksWithTheirReasonAndActor() {
		blocklist.block(Kind.IP, "1.2.3.4", "spam", "mod:a", null);
		blocklist.block(Kind.ACCOUNT, "4242", "ban evasion", "mod:b", Duration.ofHours(1));

		assertThat(blocklist.list()).hasSize(2)
			.anySatisfy(e -> {
				assertThat(e.kind()).isEqualTo(Kind.IP);
				assertThat(e.value()).isEqualTo("1.2.3.4");
				assertThat(e.reason()).isEqualTo("spam");
				assertThat(e.actor()).isEqualTo("mod:a");
				assertThat(e.expiresAt()).isNull();
			})
			.anySatisfy(e -> {
				assertThat(e.kind()).isEqualTo(Kind.ACCOUNT);
				assertThat(e.expiresAt()).isNotNull();
			});
	}

	@Test
	void aBlankValueIsIgnoredRatherThanStored() {
		blocklist.block(Kind.IP, "  ", "oops", null, null);
		blocklist.block(Kind.IP, null, "oops", null, null);

		assertThat(blocklist.list()).isEmpty();
		assertThat(blocklist.isIpBlocked("")).isFalse();
	}
}
