package net.osparty.api.web.ws;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import net.osparty.api.party.LocalPartyAdmissionService;
import net.osparty.api.repository.FakeAdvertisementRepository;
import net.osparty.api.repository.InMemoryAccountCredentialRepository;
import net.osparty.api.repository.InMemoryAccountRecoveryRepository;
import net.osparty.api.repository.InMemoryAdReportRepository;
import net.osparty.api.repository.InMemoryDiscordLinkRepository;
import net.osparty.api.service.AccountAuthService;
import net.osparty.api.service.DisabledAdReportService;
import net.osparty.api.service.DisabledVoiceChannelService;
import net.osparty.api.service.DiscordLinkService;
import net.osparty.api.service.LocalCouplingCodeStore;
import net.osparty.api.service.PlayerIdService;
import net.osparty.api.transport.SocketSession;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * Who may write an account's Discord link, when the account already holds a credential and new enrolment is
 * switched off.
 *
 * <p>This is the takeover chain the {@code !enrolmentEnabled()} short-circuit opened. Pausing enrolment is
 * the posture the auth docs recommend, and it must be strictly safer, not less safe. Before the fix, an
 * unauthenticated caller could -- precisely because enrolment was off -- clear a victim's verified link,
 * plant its own, and drive Discord recovery off it onto an enrolled account. So the bar for link and unlink
 * is "hold this account's credential", and it does not soften when enrolment is paused. The companion
 * enrolment-on cases live in {@link BoardBroadcasterRecoveryTest}.
 */
class BoardBroadcasterLinkOwnershipTest {
	private static final long ACCOUNT = 4242L;

	private final ObjectMapper mapper = new ObjectMapper();
	private InMemoryDiscordLinkRepository linkRepo;
	private BoardBroadcaster board;
	private CollectingSession attacker;

	@BeforeEach
	void setUp() {
		InMemoryAccountCredentialRepository credentials = new InMemoryAccountCredentialRepository();
		// The account has already enrolled a device -- so it holds a credential -- but new enrolment is now
		// switched off. This is the state the fix protects: a credentialed account whose owner is absent.
		credentials.insert("an-existing-device-token-hash", ACCOUNT, null);
		AccountAuthService auth = new AccountAuthService(credentials,
			new InMemoryAccountRecoveryRepository(), new LocalCouplingCodeStore(), false);

		linkRepo = new InMemoryDiscordLinkRepository();
		DiscordLinkService links = new DiscordLinkService(null, mapper, linkRepo,
			"test-client", "https://osparty.test/callback");

		board = new BoardBroadcaster(new FakeAdvertisementRepository(), mapper,
			new DisabledVoiceChannelService(),
			links,
			null,
			new LocalPresenceRegistry(),
			new LocalInviteBus(),
			new LocalCouplingBus(),
			null,
			new LocalBoardChangeBus(),
			new LocalPartyAdmissionService(),
			auth,
			null,
			new PlayerIdService("test-salt"),
			true, true,
			new InMemoryAdReportRepository(),
			new DisabledAdReportService(),
			null,
			true, 5,
			new SimpleMeterRegistry());

		attacker = new CollectingSession("attacker");
		board.onOpen(attacker, "9.9.9.9");
	}

	@Test
	void anUnauthenticatedSessionCannotLinkACredentialedAccountWhileEnrolmentIsOff() throws Exception {
		send(attacker, "{\"type\":\"startDiscordLink\",\"accountHash\":" + ACCOUNT + "}");

		assertThat(last(attacker, "discordLinkUrl")).isNull();
		assertThat(last(attacker, "error")).isNotNull();
	}

	@Test
	void anUnauthenticatedSessionCannotUnlinkACredentialedAccountWhileEnrolmentIsOff() throws Exception {
		linkRepo.link(ACCOUNT, "the-owners-discord-id", "Owner", true);

		send(attacker, "{\"type\":\"unlinkDiscord\",\"accountHash\":" + ACCOUNT + "}");

		assertThat(last(attacker, "error")).isNotNull();
		// The verified link the owner made is untouched -- an attacker cannot clear it to plant its own.
		assertThat(linkRepo.findByAccountHash(ACCOUNT)).isPresent();
	}

	private void send(CollectingSession session, String frame) {
		board.onMessage(session.id(), frame);
	}

	private JsonNode last(CollectingSession session, String type) throws Exception {
		JsonNode found = null;
		for (String json : session.out) {
			JsonNode node = mapper.readTree(json);
			if (type.equals(node.path("type").asText())) {
				found = node;
			}
		}
		return found;
	}

	/** A connection with no transport under it; the frames it was sent are all a test here needs. */
	private static final class CollectingSession implements SocketSession {
		private final String id;
		private final List<String> out = new ArrayList<>();

		CollectingSession(String id) {
			this.id = id;
		}

		@Override
		public String id() {
			return id;
		}

		@Override
		public boolean isOpen() {
			return true;
		}

		@Override
		public void send(byte[] frame) {
			out.add(new String(frame, StandardCharsets.UTF_8));
		}

		@Override
		public void sendText(String json) {
			out.add(json);
		}

		@Override
		public void close() {
		}

		@Override
		public boolean nodeHinted() {
			return false;
		}
	}
}
