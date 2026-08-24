package net.osparty.api.web;

import java.util.List;
import net.osparty.api.party.LiveParty;
import net.osparty.api.party.LivePartyRegistry;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * A read-only view of the live parties, for the moderation console's dashboard. Guarded, like every
 * {@code /internal} route, by {@code InternalTokenFilter}.
 *
 * <p>Reads the {@link LivePartyRegistry}, the cluster-wide merge of every node's live rooms (Redis-backed),
 * so one call sees every party with its members rather than only the pod that answered. These are the actual
 * live rooms -- people connected right now -- not the discovery board's advertisements.
 */
@RestController
@RequestMapping("/internal/parties")
public class InternalPartyController {
	private final LivePartyRegistry registry;

	public InternalPartyController(LivePartyRegistry registry) {
		this.registry = registry;
	}

	@GetMapping
	public List<LiveParty> list() {
		return registry.all();
	}
}
