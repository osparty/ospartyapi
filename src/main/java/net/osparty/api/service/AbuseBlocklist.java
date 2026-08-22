package net.osparty.api.service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

/**
 * A cluster-wide list of clients an operator has decided to refuse: a specific IP, or a specific account.
 *
 * <p>This is the one enforcement lever that is safe to act on the moment it is set, unlike the rate-limiter
 * ceilings, which are guesses until the metrics are in. A block is a deliberate human decision about one
 * client, so there is no "observe first" -- it refuses immediately. It is the backbone of the abuse console's
 * block/kick action, and it is reachable today through {@code /internal/abuse} so an operator can stop an
 * abusive client with one call before the console exists.
 *
 * <p><b>Fail open.</b> If the backing store cannot answer, {@link #isBlocked} returns false. A block is a
 * targeted control, not a volumetric defence (that is the rate limiter's job), so a store outage must not
 * disconnect the whole userbase -- it only means the handful of active blocks stop being enforced until the
 * store is back.
 *
 * <p>Enforced at the socket handshake, so a block refuses new and reconnecting connections. Closing a
 * connection that is already open the instant it is blocked needs a cross-node kick, which is a later
 * increment; until then a blocked client is gone on its next reconnect, which for the plugin is frequent.
 */
public interface AbuseBlocklist {

	/** What a block is keyed on. */
	enum Kind {
		IP,
		ACCOUNT
	}

	/**
	 * One active block. {@code expiresAt} is null for a block with no TTL.
	 *
	 * @param actor who set it, for the audit trail the console shows
	 */
	record Entry(Kind kind, String value, String reason, String actor, Instant blockedAt, Instant expiresAt) {
	}

	/**
	 * Refuse this target until {@code ttl} elapses. A null or non-positive {@code ttl} blocks with no expiry
	 * (until unblocked). Replacing an existing block for the same target is fine -- the newest wins.
	 */
	void block(Kind kind, String value, String reason, String actor, Duration ttl);

	/** Lift a block. A no-op when none was set. */
	void unblock(Kind kind, String value);

	/** Whether this target is currently blocked. Fails open (false) if the store cannot answer. */
	boolean isBlocked(Kind kind, String value);

	/** Every active block, for the console and the {@code /internal/abuse} state view. */
	List<Entry> list();

	default boolean isIpBlocked(String ip) {
		return ip != null && !ip.isBlank() && isBlocked(Kind.IP, ip);
	}

	default boolean isAccountBlocked(long accountHash) {
		return isBlocked(Kind.ACCOUNT, Long.toString(accountHash));
	}
}
