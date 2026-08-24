package net.osparty.api.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * The rate-limit settings holder without Redis under it: boot defaults, the setters the control endpoint
 * uses, and the guard that a ceiling must be positive. The Redis overlay/persist is exercised where Redis
 * runs; here {@code redis} is null, so the holder is purely in-memory.
 */
class RateLimitConfigTest {

	@Test
	void bootDefaultsAreHeldUntilChanged() {
		RateLimitConfig config = new RateLimitConfig(false, 600, 60, 200, null);

		assertThat(config.enforce()).isFalse();
		assertThat(config.framesPerWindow()).isEqualTo(600);
		assertThat(config.connectsPerWindow()).isEqualTo(60);
		assertThat(config.maxConcurrentPerIp()).isEqualTo(200);
		assertThat(config.snapshot()).isEqualTo(new RateLimitConfig.Snapshot(false, 600, 60, 200));
	}

	@Test
	void settersChangeTheHeldValues() {
		RateLimitConfig config = new RateLimitConfig(false, 600, 60, 200, null);

		config.setEnforce(true);
		config.setFramesPerWindow(120);
		config.setConnectsPerWindow(30);
		config.setMaxConcurrentPerIp(50);

		assertThat(config.snapshot()).isEqualTo(new RateLimitConfig.Snapshot(true, 120, 30, 50));
	}

	@Test
	void aNonPositiveCeilingIsRejected() {
		RateLimitConfig config = new RateLimitConfig(false, 600, 60, 200, null);

		config.setFramesPerWindow(0);
		config.setConnectsPerWindow(-1);
		config.setMaxConcurrentPerIp(0);

		assertThat(config.framesPerWindow()).isEqualTo(600);
		assertThat(config.connectsPerWindow()).isEqualTo(60);
		assertThat(config.maxConcurrentPerIp()).isEqualTo(200);
	}

	@Test
	void refreshWithoutRedisIsANoOp() {
		RateLimitConfig config = new RateLimitConfig(true, 600, 60, 200, null);
		config.refresh(); // must not throw with a null redis
		assertThat(config.enforce()).isTrue();
	}
}
