package net.osparty.api.web;

import java.time.Duration;
import java.util.List;
import net.osparty.api.service.AbuseBlocklist;
import net.osparty.api.service.AbuseBlocklist.Entry;
import net.osparty.api.service.AbuseBlocklist.Kind;
import net.osparty.api.service.AbuseOffenders;
import net.osparty.api.service.RateLimitConfig;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Live abuse controls: block or unblock an IP or account, and read the current blocklist. Guarded, like
 * every {@code /internal} route, by {@code InternalTokenFilter}. This is what an operator calls today to
 * stop an abusive client, and what the abuse console's block/kick and state view will call tomorrow.
 *
 * <p>A block takes effect cluster-wide at the next connection the target opens. It does not yet close a
 * socket that is already established -- that needs a cross-node kick, a later increment -- but the plugin
 * reconnects often enough that a block bites within seconds in practice.
 */
@RestController
@RequestMapping("/internal/abuse")
public class InternalAbuseController {
	private final AbuseBlocklist blocklist;
	private final RateLimitConfig rateLimits;
	private final AbuseOffenders offenders;

	public InternalAbuseController(AbuseBlocklist blocklist, RateLimitConfig rateLimits,
		AbuseOffenders offenders) {
		this.blocklist = blocklist;
		this.rateLimits = rateLimits;
		this.offenders = offenders;
	}

	@PostMapping("/block")
	public ResponseEntity<Void> block(@RequestBody BlockRequest request) {
		if (request == null || request.kind() == null || request.value() == null || request.value().isBlank()) {
			return ResponseEntity.badRequest().build();
		}
		Duration ttl = request.ttlSeconds() == null || request.ttlSeconds() <= 0 ? null
			: Duration.ofSeconds(request.ttlSeconds());
		blocklist.block(request.kind(), request.value().trim(), request.reason(), request.actor(), ttl);
		return ResponseEntity.noContent().build();
	}

	@PostMapping("/unblock")
	public ResponseEntity<Void> unblock(@RequestBody UnblockRequest request) {
		if (request == null || request.kind() == null || request.value() == null || request.value().isBlank()) {
			return ResponseEntity.badRequest().build();
		}
		blocklist.unblock(request.kind(), request.value().trim());
		return ResponseEntity.noContent().build();
	}

	@GetMapping("/state")
	public ResponseEntity<State> state() {
		return ResponseEntity.ok(new State(blocklist.list(), rateLimits.snapshot(), offenders.recent()));
	}

	/**
	 * Change the rate-limit settings live. Only the fields present are applied, so the console can flip
	 * enforcement without restating every ceiling. Takes effect cluster-wide on the next refresh tick.
	 */
	@PostMapping("/ratelimit")
	public ResponseEntity<RateLimitConfig.Snapshot> setRateLimits(@RequestBody RateLimitUpdate update) {
		if (update == null) {
			return ResponseEntity.badRequest().build();
		}
		if (update.enforce() != null) {
			rateLimits.setEnforce(update.enforce());
		}
		if (update.framesPerWindow() != null) {
			rateLimits.setFramesPerWindow(update.framesPerWindow());
		}
		if (update.connectsPerWindow() != null) {
			rateLimits.setConnectsPerWindow(update.connectsPerWindow());
		}
		if (update.maxConcurrentPerIp() != null) {
			rateLimits.setMaxConcurrentPerIp(update.maxConcurrentPerIp());
		}
		return ResponseEntity.ok(rateLimits.snapshot());
	}

	/** @param ttlSeconds omit or non-positive for a block with no expiry (until unblocked). */
	public record BlockRequest(Kind kind, String value, String reason, String actor, Long ttlSeconds) {
	}

	public record UnblockRequest(Kind kind, String value) {
	}

	/** Every field optional: only those present are applied. */
	public record RateLimitUpdate(Boolean enforce, Integer framesPerWindow, Integer connectsPerWindow,
		Integer maxConcurrentPerIp) {
	}

	public record State(List<Entry> blocks, RateLimitConfig.Snapshot rateLimits,
		List<AbuseOffenders.Offender> offenders) {
	}
}
