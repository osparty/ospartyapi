package net.osparty.api.model;

import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.JsonDeserializer;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.annotation.JsonDeserialize;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * One member of an advertised party.
 *
 * <p>{@code accountHash} is server-side only: it is stored with the ad and drives badges, voice access and
 * bans, but it never reaches another player. Every ad leaves the board through {@link #publicView}, which
 * zeroes it, and a zero is not serialised at all -- so on the wire a member is a name, an optional badge
 * list and a {@code playerId}. A client that still sends a hash for itself (an older plugin, or the host
 * describing itself) is read as before; a client naming somebody else can only do so by id, which
 * {@link net.osparty.api.service.PlayerIdService#resolveMembers} turns back into a hash on arrival.
 */
@Data
@NoArgsConstructor
@AllArgsConstructor
@JsonDeserialize(using = Member.MemberDeserializer.class)
public class Member {
	private String name;
	@JsonInclude(JsonInclude.Include.NON_DEFAULT)
	private long accountHash;
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private List<String> badges;
	/**
	 * The account's public, non-reversible id -- stamped on outbound copies by
	 * {@link net.osparty.api.service.PlayerIdService#enrichAds}. On a stored member it is set only when the
	 * server could not resolve the id a host reported back to a hash; otherwise it is computed fresh for the
	 * wire, the same as {@code badges}.
	 */
	@JsonInclude(JsonInclude.Include.NON_NULL)
	private String playerId;

	public Member(String name, long accountHash) {
		this(name, accountHash, null, null);
	}

	public Member(String name, long accountHash, List<String> badges) {
		this(name, accountHash, badges, null);
	}

	/** This member as another player may see it: everything but the account hash. */
	public Member publicView() {
		return accountHash == 0 ? this : new Member(name, 0, badges, playerId);
	}

	/** {@link #publicView()} over a whole list; the list itself when nothing in it carries a hash. */
	public static List<Member> publicView(List<Member> members) {
		if (members == null) {
			return null;
		}
		boolean any = false;
		for (Member member : members) {
			if (member != null && member.accountHash != 0) {
				any = true;
				break;
			}
		}
		if (!any) {
			return members;
		}
		List<Member> out = new ArrayList<>(members.size());
		for (Member member : members) {
			out.add(member == null ? null : member.publicView());
		}
		return out;
	}

	public static class MemberDeserializer extends JsonDeserializer<Member> {
		@Override
		public Member deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
			if (p.currentToken() == JsonToken.VALUE_STRING) {
				return new Member(p.getValueAsString(), 0L);
			}
			JsonNode node = p.getCodec().readTree(p);
			if (node.isTextual()) {
				return new Member(node.asText(), 0L);
			}
			String name = node.hasNonNull("name") ? node.get("name").asText() : null;
			long accountHash = node.hasNonNull("accountHash") ? node.get("accountHash").asLong() : 0L;
			String playerId = node.hasNonNull("playerId") ? node.get("playerId").asText() : null;
			return new Member(name, accountHash, null, playerId);
		}
	}
}
