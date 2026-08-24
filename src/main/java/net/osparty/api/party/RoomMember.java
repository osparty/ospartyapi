package net.osparty.api.party;

import net.osparty.api.party.protocol.Outbound;

/**
 * One member's live presence in a {@link PartyRoom}. Identity and roster {@link Status} are
 * server-authoritative (assigned/changed only by the owner node). Held entirely in RAM — never written to
 * Redis (PARTY_V2_MIGRATION.md §10/§11).
 *
 * <p>Deliberately holds <em>no</em> live state. Member snapshots are relayed to peers and forgotten; a
 * member seated later gets its baseline from a {@code resync} the peers answer, not from anything stored
 * here (PARTY_V2_OPTIMIZATION.md §5.2). Storing the last snapshot was wrong the moment frames stopped being
 * complete — the owner would have been replaying a fragment while believing it a full picture.
 */
final class RoomMember {
	enum Status { HOST, MEMBER, PENDING }

	final long memberId;
	volatile String name;
	volatile long accountHash;
	volatile Status status;
	volatile String role;
	volatile boolean learner;
	volatile boolean teacher;
	volatile boolean invited;
	/**
	 * The chat ceiling's fixed window: when it opened and how many lines have gone out in it. Nothing about
	 * the player, so not the live state this class keeps out; guarded by the room lock like everything else.
	 */
	private long chatWindowStartedAt;
	private int chatsInWindow;

	RoomMember(long memberId, String name, long accountHash, Status status) {
		this.memberId = memberId;
		this.name = name;
		this.accountHash = accountHash;
		this.status = status;
	}

	/** Whether one more chat line fits this member's window, counting it if so. Call under the room lock. */
	boolean allowChat(long now, long windowMs, int limit) {
		if (now - chatWindowStartedAt >= windowMs) {
			chatWindowStartedAt = now;
			chatsInWindow = 0;
		}
		return ++chatsInWindow <= limit;
	}

	/**
	 * This member as the roster reports it. {@code offline} comes from the room rather than from here: it is
	 * a fact about the connection, and a member deliberately knows nothing about connections.
	 */
	Outbound.RosterEntry toRosterEntry(boolean offline, String playerId) {
		return new Outbound.RosterEntry(memberId, name, accountHash, playerId, status.name(), role, learner,
			teacher, offline);
	}
}
