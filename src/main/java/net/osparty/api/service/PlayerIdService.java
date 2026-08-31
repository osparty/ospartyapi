package net.osparty.api.service;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.List;
import net.osparty.api.model.Advertisement;
import net.osparty.api.model.Member;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * The public name for an OSRS character: a short opaque string derived from its account hash, stable for the
 * life of that character and safe to show to everybody.
 *
 * <p><b>What it is for.</b> A player's display name changes; the person does not. Showing a player id beside
 * the name means a rename is visible as what it is -- same id, new name -- instead of looking like a
 * stranger. That is the whole feature, and it is why the id has to be stable and public.
 *
 * <p><b>Why the raw account hash cannot be that id.</b> It is the thing a client asserts to claim an
 * identity. Publishing it hands out the one input needed to impersonate someone, and it is exactly what made
 * trust-on-first-use enrolment unsafe: whoever enrols a hash first owns it, so a harvestable hash is a
 * squattable account. Deriving a separate id lets the public half be as public as we like while the account
 * hash never leaves the client that owns it.
 *
 * <p><b>Why salted.</b> An account hash is a 64-bit integer, and Jagex does not promise it is uniformly
 * distributed over that space. An unsalted digest would be a dictionary attack against whatever the real
 * distribution turns out to be -- derive ids for every plausible hash once, then reverse any id for free. A
 * server-held salt makes the mapping uncomputable off our machines however small the real input space is.
 *
 * <p><b>Why 60 bits.</b> Ids collide by the birthday bound, not by population: at a million characters, 40
 * bits collides about half the time and two unrelated players would share a public identity. Twelve
 * Crockford base32 characters is 60 bits, which holds the same population under a one-in-a-million collision
 * chance. Crockford because these get read aloud and typed back: no I, L, O or U, so nothing reads as
 * something else.
 *
 * <p><b>The way back.</b> Clients only ever learn each other's ids, so a host describing its party names the
 * members by id -- and the server still keys badges, voice access and bans on the hash. {@link #remember}
 * records every account the live party layer seats under the id derived for it, and {@link #resolve} is the
 * server-only lookup that turns an id a client hands back into that hash. The id stays non-reversible to
 * everyone but us.
 */
@Service
public class PlayerIdService {
	private static final Logger log = LoggerFactory.getLogger(PlayerIdService.class);

	/** Crockford base32: digits then consonant-heavy letters, with I/L/O/U removed as look-alikes. */
	private static final char[] ALPHABET = "0123456789ABCDEFGHJKMNPQRSTVWXYZ".toCharArray();
	private static final int CHARS = 12;
	/** Grouped for reading: {@code ABCD-EFGH-JKMN}. */
	private static final int GROUP = 4;

	/**
	 * Used when nothing is configured. Dev and test only: it is in public source, so ids derived from it are
	 * computable by anyone and prove nothing. Production sets a real one and must never change it -- the salt
	 * is part of every id, so rotating it renames every player at once.
	 */
	private static final String DEV_SALT = "osparty-dev-salt-not-for-production";

	private final byte[] salt;
	private final PlayerIdIndex index;

	/** Ids over an in-memory index: for tests and anything else that builds this by hand. */
	public PlayerIdService(String salt) {
		this(salt, new LocalPlayerIdIndex());
	}

	@Autowired
	public PlayerIdService(@Value("${app.auth.player-id-salt:}") String salt, PlayerIdIndex index) {
		if (salt == null || salt.isBlank()) {
			log.error("app.auth.player-id-salt is not set: falling back to the public development salt. "
				+ "Player ids are derivable by anyone until this is configured.");
			this.salt = DEV_SALT.getBytes(StandardCharsets.UTF_8);
		}
		else {
			this.salt = salt.getBytes(StandardCharsets.UTF_8);
		}
		this.index = index;
	}

	/**
	 * The public id for {@code accountHash}, or null when there is no account (logged out, or a client that
	 * never reported one). Null rather than a placeholder: an id that several people share would defeat the
	 * one thing the id is for.
	 */
	public String of(long accountHash) {
		if (accountHash == 0 || accountHash == -1) {
			return null;
		}
		byte[] digest = sha256(accountHash);
		StringBuilder out = new StringBuilder(CHARS + CHARS / GROUP);
		for (int i = 0; i < CHARS; i++) {
			if (i > 0 && i % GROUP == 0) {
				out.append('-');
			}
			// Five bits per character, walked across the digest rather than taken from one byte each, so all
			// 60 bits come from the hash instead of 12 bytes contributing five bits apiece.
			int bit = i * 5;
			int value = ((digest[bit / 8] & 0xFF) << 8 | (digest[bit / 8 + 1] & 0xFF)) >> (11 - bit % 8);
			out.append(ALPHABET[value & 0x1F]);
		}
		return out.toString();
	}

	/**
	 * Record an account the server has just seen, so its public id can be turned back into this hash later.
	 * Called wherever a connection tells us who it is; a no-op for "no account".
	 */
	public void remember(long accountHash) {
		String id = of(accountHash);
		if (id != null) {
			index.put(id, accountHash);
		}
	}

	/** The account hash behind {@code playerId}, or 0 when the server has never seen that account. */
	public long resolve(String playerId) {
		return playerId == null || playerId.isBlank() ? 0 : index.get(playerId);
	}

	/**
	 * A host's member list as it arrives, with each member the client could only name by id turned back into
	 * one the server can key on. A member the client sent with a hash is left alone (an older plugin); one
	 * whose id resolves becomes a plain hash-carrying member, with the id dropped because
	 * {@link #enrichAds} derives it again on the way out; one whose id does not resolve keeps the id it came
	 * with, so it still shows as itself on the board even before the server can attach anything to it.
	 *
	 * <p>The shape produced is deliberately the one a stored ad already holds -- name plus hash, nothing
	 * else -- so that a heartbeat carrying the same roster compares equal to what is stored and is not
	 * announced as a change.
	 */
	public List<Member> resolveMembers(List<Member> members) {
		if (members == null || members.isEmpty()) {
			return members;
		}
		List<Member> out = new ArrayList<>(members.size());
		for (Member member : members) {
			if (member == null || member.getAccountHash() != 0 || member.getPlayerId() == null) {
				out.add(member);
				continue;
			}
			long hash = resolve(member.getPlayerId());
			out.add(hash != 0 ? new Member(member.getName(), hash)
				: new Member(member.getName(), 0, member.getBadges(), member.getPlayerId()));
		}
		return out;
	}

	/**
	 * Stamp {@code playerId} onto a copy of each ad -- its host, and each member of its list -- leaving the
	 * stored/internal objects and anything with nothing to stamp untouched.
	 *
	 * <p>The board ad's member list is a second place {@code accountHash} used to ride to a client --
	 * separate from, and touched by none of, the fix that stopped it riding the live-party payload (see
	 * WEBSOCKET_AUTH_RESEARCH.md §10.3). It is broadcast to every board subscriber, not just party members,
	 * on every {@code hosted}/{@code created}/{@code updated}/{@code snapshot} frame. This is the wire-side
	 * substitute; the hash itself is dropped at the broadcaster's wire boundary, so what a client sees of
	 * anyone but itself is the id and nothing else.
	 *
	 * <p>Same shape as {@link net.osparty.api.service.DiscordBadgeService#enrichAds}, called at the same
	 * handful of sites, immediately after it: an ad's members are enriched with badges and a player id right
	 * before they leave this service, never as something stored.
	 */
	public List<Advertisement> enrichAds(List<Advertisement> ads) {
		List<Advertisement> out = new ArrayList<>(ads.size());
		for (Advertisement ad : ads) {
			out.add(enrich(ad));
		}
		return out;
	}

	private Advertisement enrich(Advertisement ad) {
		String hostPlayerId = of(ad.getHostAccountHash());
		List<Member> members = ad.getMembers();
		boolean anyMember = false;
		if (members != null) {
			for (Member member : members) {
				if (member.getAccountHash() != 0) {
					anyMember = true;
					break;
				}
			}
		}
		if (hostPlayerId == null && !anyMember) {
			return ad;
		}
		Advertisement copy = Advertisement.copyOf(ad);
		copy.setHostPlayerId(hostPlayerId);
		if (anyMember) {
			List<Member> enriched = new ArrayList<>(members.size());
			for (Member member : members) {
				// A member the server could not put a hash behind keeps the id its host reported for it.
				String playerId = member.getAccountHash() != 0 ? of(member.getAccountHash()) : member.getPlayerId();
				enriched.add(new Member(member.getName(), member.getAccountHash(), member.getBadges(), playerId));
			}
			copy.setMembers(enriched);
		}
		return copy;
	}

	private byte[] sha256(long accountHash) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			digest.update(salt);
			digest.update(ByteBuffer.allocate(Long.BYTES).putLong(accountHash).array());
			return digest.digest();
		}
		catch (NoSuchAlgorithmException e) {
			// Every JVM ships SHA-256; this cannot happen on a platform that could have started.
			throw new IllegalStateException("SHA-256 unavailable", e);
		}
	}
}
