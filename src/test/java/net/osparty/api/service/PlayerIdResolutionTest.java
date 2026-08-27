package net.osparty.api.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import net.osparty.api.model.Advertisement;
import net.osparty.api.model.Member;
import org.junit.jupiter.api.Test;

/**
 * The server-only way back from a public id to the account hash behind it, and the two ends of the wire
 * that depend on it: a host reporting its party by id on the way in, and nobody's hash on the way out.
 */
class PlayerIdResolutionTest {
	private final PlayerIdService ids = new PlayerIdService("a-test-salt");

	@Test
	void anAccountTheServerHasSeenResolvesFromItsIdAndOnlyFromItsId() {
		ids.remember(4242L);

		assertThat(ids.resolve(ids.of(4242L))).isEqualTo(4242L);
		assertThat(ids.resolve(ids.of(999L))).isZero();
		assertThat(ids.resolve(null)).isZero();
		assertThat(ids.resolve("")).isZero();
	}

	@Test
	void rememberingNoAccountRecordsNothing() {
		ids.remember(0);
		ids.remember(-1);

		assertThat(ids.resolve(ids.of(-1))).isZero();
	}

	@Test
	void aHostsMemberListIsResolvedToTheShapeTheStoreHolds() {
		ids.remember(222L);
		List<Member> reported = List.of(
			new Member("Alice", 4242L),
			new Member("Bob", 0, null, ids.of(222L)),
			new Member("Carol", 0, null, "NEVR-SEEN-0000"));

		List<Member> resolved = ids.resolveMembers(reported);

		// A hash the client sent (an older plugin) is kept as sent.
		assertThat(resolved.get(0)).isEqualTo(new Member("Alice", 4242L));
		// A known id becomes the plain name-plus-hash the store already holds -- no id, so a repeat of the
		// same roster compares equal to what is stored instead of reading as a change every heartbeat.
		assertThat(resolved.get(1)).isEqualTo(new Member("Bob", 222L));
		// An unknown id is kept, so the member still shows as itself on the board.
		assertThat(resolved.get(2)).isEqualTo(new Member("Carol", 0, null, "NEVR-SEEN-0000"));
	}

	@Test
	void enrichmentStampsTheHostAndKeepsAnUnresolvedMembersId() {
		Advertisement ad = new Advertisement();
		ad.setId("p1");
		ad.setHost("Alice");
		ad.setHostAccountHash(4242L);
		ad.setMembers(List.of(new Member("Alice", 4242L), new Member("Carol", 0, null, "NEVR-SEEN-0000")));

		Advertisement enriched = ids.enrichAds(List.of(ad)).get(0);

		assertThat(enriched.getHostPlayerId()).isEqualTo(ids.of(4242L));
		assertThat(enriched.getMembers().get(0).getPlayerId()).isEqualTo(ids.of(4242L));
		assertThat(enriched.getMembers().get(1).getPlayerId()).isEqualTo("NEVR-SEEN-0000");
		// Enrichment adds; the stored ad and the hashes on the copy are the wire boundary's business.
		assertThat(ad.getHostPlayerId()).isNull();
		assertThat(enriched.getHostAccountHash()).isEqualTo(4242L);
	}

	@Test
	void enrichmentStampsTheHostEvenWhenNoMemberCarriesAHash() {
		Advertisement ad = new Advertisement();
		ad.setId("p1");
		ad.setHost("Alice");
		ad.setHostAccountHash(4242L);
		ad.setMembers(List.of(new Member("Alice", 0L)));

		assertThat(ids.enrichAds(List.of(ad)).get(0).getHostPlayerId()).isEqualTo(ids.of(4242L));
	}

	@Test
	void thePublicViewOfAMemberIsEverythingButTheHash() {
		Member member = new Member("Bob", 222L, List.of("developer"), "BOB0-0000-0000");

		Member view = member.publicView();

		assertThat(view.getAccountHash()).isZero();
		assertThat(view.getName()).isEqualTo("Bob");
		assertThat(view.getBadges()).containsExactly("developer");
		assertThat(view.getPlayerId()).isEqualTo("BOB0-0000-0000");
		// Already public: the same object, not a needless copy.
		assertThat(view.publicView()).isSameAs(view);
	}

	@Test
	void thePublicViewOfAListLeavesAHashlessListAlone() {
		List<Member> members = List.of(new Member("Bob", 0L), new Member("Carol", 0, null, "CRL0-0000-0000"));

		assertThat(Member.publicView(members)).isSameAs(members);
		assertThat(Member.publicView(null)).isNull();
		assertThat(Member.publicView(List.of(new Member("Bob", 222L))).get(0).getAccountHash()).isZero();
	}
}
