package net.osparty.api.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.List;
import net.osparty.api.party.LiveParty;
import net.osparty.api.party.LivePartyRegistry;
import org.junit.jupiter.api.Test;

/** The endpoint is a thin read: it returns the registry's cluster-wide merge verbatim. */
class InternalPartyControllerTest {

	@Test
	void returnsTheRegistrysLiveParties() {
		LivePartyRegistry registry = mock(LivePartyRegistry.class);
		LiveParty party = new LiveParty("room-1", "cox", "Alice", "node-a", 5, 3, 3, 0,
			List.of("Alice", "Bob", "Cara"), System.currentTimeMillis());
		when(registry.all()).thenReturn(List.of(party));

		List<LiveParty> out = new InternalPartyController(registry).list();

		assertThat(out).singleElement().satisfies(p -> {
			assertThat(p.host()).isEqualTo("Alice");
			assertThat(p.members()).isEqualTo(3);
			assertThat(p.memberNames()).containsExactly("Alice", "Bob", "Cara");
		});
	}
}
