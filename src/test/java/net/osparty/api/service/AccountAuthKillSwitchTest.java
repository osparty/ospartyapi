package net.osparty.api.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import net.osparty.api.repository.InMemoryAccountCredentialRepository;
import net.osparty.api.repository.InMemoryAccountRecoveryRepository;
import org.junit.jupiter.api.Test;

/**
 * The enrolment kill-switch is absolute: while it is off, no path mints a credential.
 *
 * <p>These pin the fix for the hole where the switch stopped only the front door ({@link
 * AccountAuthService#enrol}) while recovery -- a code, or a proven Discord link -- stayed a second one. An
 * operator who turned enrolment off to be safe was, before this, still handing out credentials through
 * recovery, so an attacker could obtain one on any account despite the switch.
 */
class AccountAuthKillSwitchTest {
	private static final long ACCOUNT = 4242L;

	private final InMemoryAccountCredentialRepository store = new InMemoryAccountCredentialRepository();
	private final InMemoryAccountRecoveryRepository recovery = new InMemoryAccountRecoveryRepository();
	private final AccountAuthService off = new AccountAuthService(store, recovery,
		new LocalCouplingCodeStore(), false);

	@Test
	void aRecoveryCodeCannotBeRedeemedWhileEnrolmentIsOff() {
		// Codes may still be minted (they are inert while the switch is off); redeeming one must not enrol.
		List<String> codes = off.issueRecoveryCodes(ACCOUNT);
		assertThat(codes).isNotEmpty();

		assertThat(off.redeemRecoveryCode(ACCOUNT, codes.get(0), "1.2.3.4", null)).isEmpty();
		assertThat(store.countActiveByAccountHash(ACCOUNT)).isZero();
	}

	@Test
	void aRedeemAttemptDoesNotEvenSpendTheCodeWhileEnrolmentIsOff() {
		List<String> codes = off.issueRecoveryCodes(ACCOUNT);
		assertThat(off.recoveryCodesRemaining(ACCOUNT)).isEqualTo(10);

		off.redeemRecoveryCode(ACCOUNT, codes.get(0), "1.2.3.4", null);

		// The guard is checked before the code is marked used, so a code is not burned on an enrolment the
		// switch was never going to allow -- the sheet still works once the switch is turned back on.
		assertThat(off.recoveryCodesRemaining(ACCOUNT)).isEqualTo(10);
	}

	@Test
	void discordRecoveryDoesNotMintACredentialWhileEnrolmentIsOff() {
		assertThat(off.enrolVerified(ACCOUNT, "1.2.3.4", null, "Discord")).isEmpty();
		assertThat(store.countActiveByAccountHash(ACCOUNT)).isZero();
	}

	@Test
	void turningEnrolmentBackOnRestoresRecovery() {
		List<String> codes = off.issueRecoveryCodes(ACCOUNT);
		AccountAuthService on = new AccountAuthService(store, recovery, new LocalCouplingCodeStore(), true);

		assertThat(on.redeemRecoveryCode(ACCOUNT, codes.get(0), "1.2.3.4", null)).isPresent();
		assertThat(store.countActiveByAccountHash(ACCOUNT)).isEqualTo(1);
	}
}
