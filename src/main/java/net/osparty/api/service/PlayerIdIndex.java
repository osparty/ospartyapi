package net.osparty.api.service;

/**
 * The way back from a public player id to the account hash it was derived from -- for this service's own
 * use, never for a client.
 *
 * <p>Clients no longer receive anyone's account hash but their own, so when a host reports who is in its
 * party it can only name the other members by their public id. The server still needs the hash behind each
 * one -- Discord badges, voice access and ad bans are all keyed on it -- and the id is deliberately not
 * reversible. This is the lookup that squares that: every account that connects is recorded under the id
 * the server itself derived for it, so an id a client hands back can be turned into the hash the server
 * already knew.
 *
 * <p>Nothing here is a secret a client did not already give us, and nothing here is reachable from a
 * client: an id resolves only on the server, to a hash that stays there.
 */
public interface PlayerIdIndex {
	/** Record that {@code playerId} is the public id of {@code accountHash}. */
	void put(String playerId, long accountHash);

	/** @return the account hash behind {@code playerId}, or 0 when it has never been seen. */
	long get(String playerId);
}
