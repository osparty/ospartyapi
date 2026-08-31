package net.osparty.api.web.ws;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.socket.WebSocketSession;

/**
 * The {@code similar} lookup a client makes before it advertises, so its user can be asked whether
 * they would rather join something already running than split the pool.
 *
 * <p>The answer is only useful if it is joinable, so most of these are about what it leaves out.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@TestPropertySource(properties = {
	"app.ws.reconcile-interval-ms=150",
	"app.socket.port=0"})
class SimilarPartiesSocketTest {
	@Autowired
	private net.osparty.api.party.netty.NettySocketServer socketServer;

	@Autowired
	private ObjectMapper mapper;

	@Test
	void findsAnOpenPartyRunningTheSameThing() throws Exception {
		BlockingQueue<JsonNode> hostMsgs = new LinkedBlockingQueue<>();
		BlockingQueue<JsonNode> askerMsgs = new LinkedBlockingQueue<>();
		WebSocketSession host = connect(hostMsgs);
		WebSocketSession asker = connect(askerMsgs);
		try {
			subscribe(asker, askerMsgs);
			String id = host(host, hostMsgs, "SimHostA", "cox", "pp-sim-a", 3, false);
			awaitOnBoard(askerMsgs, id);

			JsonNode answer = ask(asker, askerMsgs, "cox", false);
			assertThat(ids(answer)).contains(id);
		}
		finally {
			host.close();
			asker.close();
		}
	}

	@Test
	void ignoresAnotherActivityAndTheOtherMode() throws Exception {
		BlockingQueue<JsonNode> hostMsgs = new LinkedBlockingQueue<>();
		BlockingQueue<JsonNode> askerMsgs = new LinkedBlockingQueue<>();
		WebSocketSession host = connect(hostMsgs);
		WebSocketSession asker = connect(askerMsgs);
		try {
			subscribe(asker, askerMsgs);
			String id = host(host, hostMsgs, "SimHostB", "tob", "pp-sim-b", 5, false);
			awaitOnBoard(askerMsgs, id);

			// Same activity but the other mode is a different party as far as anyone looking is concerned.
			assertThat(ids(ask(asker, askerMsgs, "tob", true))).doesNotContain(id);
			assertThat(ids(ask(asker, askerMsgs, "cox", false))).doesNotContain(id);
			assertThat(ids(ask(asker, askerMsgs, "tob", false))).contains(id);
		}
		finally {
			host.close();
			asker.close();
		}
	}

	@Test
	void leavesOutTheAskersOwnParty() throws Exception {
		BlockingQueue<JsonNode> hostMsgs = new LinkedBlockingQueue<>();
		WebSocketSession host = connect(hostMsgs);
		try {
			subscribe(host, hostMsgs);
			String id = host(host, hostMsgs, "SimHostC", "nex", "pp-sim-c", 4, false);
			awaitOnBoard(hostMsgs, id);

			// Suggesting someone join the party they are hosting is worse than suggesting nothing.
			assertThat(ids(ask(host, hostMsgs, "nex", false))).doesNotContain(id);
		}
		finally {
			host.close();
		}
	}

	@Test
	void leavesOutAFullParty() throws Exception {
		BlockingQueue<JsonNode> hostMsgs = new LinkedBlockingQueue<>();
		BlockingQueue<JsonNode> askerMsgs = new LinkedBlockingQueue<>();
		WebSocketSession host = connect(hostMsgs);
		WebSocketSession asker = connect(askerMsgs);
		try {
			// Capacity one, and the host is already in it, so there is nothing to join.
			subscribe(asker, askerMsgs);
			String id = host(host, hostMsgs, "SimHostD", "corp", "pp-sim-d", 1, false);
			awaitOnBoard(askerMsgs, id);

			assertThat(ids(ask(asker, askerMsgs, "corp", false))).doesNotContain(id);
		}
		finally {
			host.close();
			asker.close();
		}
	}

	@Test
	void answersEmptyWithoutAnActivity() throws Exception {
		BlockingQueue<JsonNode> msgs = new LinkedBlockingQueue<>();
		WebSocketSession session = connect(msgs);
		try {
			BoardChannel.send(session, "{\"type\":\"similar\"}");
			JsonNode answer = awaitWhere(msgs, m -> "similar".equals(type(m)), "similar answer");
			assertThat(ids(answer)).isEmpty();
		}
		finally {
			session.close();
		}
	}

	// ---- helpers -----------------------------------------------------------

	private String host(WebSocketSession session, BlockingQueue<JsonNode> msgs, String name,
		String activity, String passphrase, int capacity, boolean hardMode) throws Exception {
		BoardChannel.send(session, "{\"type\":\"host\",\"key\":\"k-" + passphrase + "\",\"request\":"
			+ "{\"activity\":\"" + activity + "\",\"host\":\"" + name + "\",\"capacity\":" + capacity
			+ ",\"hardMode\":" + hardMode + ",\"passphrase\":\"" + passphrase + "\"}}");
		JsonNode hosted = awaitWhere(msgs, m -> "hosted".equals(type(m)), "hosted ack");
		return hosted.path("ad").path("id").asText();
	}

	/** Subscribe and wait for the first snapshot, so later frames are the changes we are watching for. */
	private void subscribe(WebSocketSession session, BlockingQueue<JsonNode> msgs) throws Exception {
		BoardChannel.send(session, "{\"type\":\"subscribe\"}");
		awaitWhere(msgs, m -> "snapshot".equals(type(m)), "snapshot");
	}

	/**
	 * The lookup reads the reconciled board rather than the store, so wait until the advertisement has
	 * reached it. A created delta is what says it has.
	 */
	private void awaitOnBoard(BlockingQueue<JsonNode> msgs, String id) throws Exception {
		awaitWhere(msgs, m -> {
			if (!"batch".equals(type(m))) {
				return false;
			}
			for (JsonNode ad : m.path("created")) {
				if (id.equals(ad.path("id").asText())) {
					return true;
				}
			}
			return false;
		}, "advertisement " + id + " on the board");
	}

	private JsonNode ask(WebSocketSession session, BlockingQueue<JsonNode> msgs, String activity,
		boolean hardMode) throws Exception {
		BoardChannel.send(session, "{\"type\":\"similar\",\"activity\":\"" + activity
			+ "\",\"hardMode\":" + hardMode + "}");
		return awaitWhere(msgs, m -> "similar".equals(type(m)), "similar answer");
	}

	private static List<String> ids(JsonNode answer) {
		List<String> ids = new ArrayList<>();
		for (JsonNode ad : answer.path("ads")) {
			ids.add(ad.path("id").asText());
		}
		return ids;
	}

	private WebSocketSession connect(BlockingQueue<JsonNode> messages) throws Exception {
		return BoardChannel.connect(socketServer.boundPort(), mapper, messages);
	}

	private static String type(JsonNode msg) {
		return msg.path("type").asText();
	}

	private JsonNode awaitWhere(BlockingQueue<JsonNode> messages, Predicate<JsonNode> match, String desc)
		throws InterruptedException {
		long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
		while (System.nanoTime() < deadline) {
			JsonNode msg = messages.poll(5, TimeUnit.SECONDS);
			if (msg != null && match.test(msg)) {
				return msg;
			}
		}
		throw new AssertionError("Timed out waiting for " + desc);
	}
}
