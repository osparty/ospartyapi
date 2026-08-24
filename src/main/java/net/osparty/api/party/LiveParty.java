package net.osparty.api.party;

import com.fasterxml.jackson.annotation.JsonProperty;
import java.util.List;

/**
 * An immutable snapshot of one live party room, for the cluster-wide {@link LivePartyRegistry} and the
 * moderation dashboard behind it. Unlike an {@link net.osparty.api.model.Advertisement} (the board listing
 * that lets someone <em>find</em> a party) this is the party itself: the room that exists on its owner node
 * with people connected to it.
 *
 * <p>The {@link JsonProperty} names pin the wire form so it round-trips through Redis regardless of how the
 * compiler kept parameter names.
 *
 * @param members   seats taken, including any held for a member whose connection briefly dropped
 * @param connected seats with a live socket behind them right now
 * @param pending   applicants waiting for the host to admit them
 * @param since     when the room was created on its node (epoch millis)
 */
public record LiveParty(
	@JsonProperty("id") String id,
	@JsonProperty("activity") String activity,
	@JsonProperty("host") String host,
	@JsonProperty("node") String node,
	@JsonProperty("capacity") int capacity,
	@JsonProperty("members") int members,
	@JsonProperty("connected") int connected,
	@JsonProperty("pending") int pending,
	@JsonProperty("memberNames") List<String> memberNames,
	@JsonProperty("since") long since) {
}
