package net.osparty.api.party.netty;

import static org.assertj.core.api.Assertions.assertThat;

import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;

/**
 * The per-address concurrency ceiling: how many sockets one address may hold open at once. Observe mode
 * counts a breach but never refuses; enforce mode refuses beyond the ceiling. The frame/connect rate
 * windows are exercised implicitly by the transport suite.
 */
class SocketRateLimiterTest {

	@Test
	void observeModeCountsButNeverRefusesAConcurrencyBreach() {
		SocketRateLimiter limiter = new SocketRateLimiter(false, new SimpleMeterRegistry());

		for (int i = 0; i < SocketRateLimiter.MAX_CONCURRENT_PER_IP; i++) {
			assertThat(limiter.registerConnection("1.2.3.4")).isTrue();
		}
		// One past the ceiling: observed, but still allowed because enforcement is off.
		assertThat(limiter.registerConnection("1.2.3.4")).isTrue();
	}

	@Test
	void enforceModeRefusesBeyondTheCeilingPerAddress() {
		SocketRateLimiter limiter = new SocketRateLimiter(true, new SimpleMeterRegistry());

		for (int i = 0; i < SocketRateLimiter.MAX_CONCURRENT_PER_IP; i++) {
			assertThat(limiter.registerConnection("1.2.3.4")).isTrue();
		}
		assertThat(limiter.registerConnection("1.2.3.4")).isFalse();
		// The ceiling is per address, so a different one is unaffected.
		assertThat(limiter.registerConnection("5.6.7.8")).isTrue();
	}

	@Test
	void deregisteringFreesTheAddressToConnectAgain() {
		SocketRateLimiter limiter = new SocketRateLimiter(true, new SimpleMeterRegistry());

		for (int i = 0; i < SocketRateLimiter.MAX_CONCURRENT_PER_IP; i++) {
			limiter.registerConnection("1.2.3.4");
		}
		assertThat(limiter.registerConnection("1.2.3.4")).isFalse();

		// Every socket the address held closes; it may connect once more.
		for (int i = 0; i <= SocketRateLimiter.MAX_CONCURRENT_PER_IP; i++) {
			limiter.deregisterConnection("1.2.3.4");
		}
		assertThat(limiter.registerConnection("1.2.3.4")).isTrue();
	}

	@Test
	void aNullAddressIsAlwaysAllowed() {
		SocketRateLimiter limiter = new SocketRateLimiter(true, new SimpleMeterRegistry());
		assertThat(limiter.registerConnection(null)).isTrue();
		limiter.deregisterConnection(null); // must not throw
	}
}
