package net.nestworld.inspector.sdk.model;

import java.util.Map;
import java.util.Set;

/**
 * What every player may know about the server (section {@code core.public}, SDK 0.4.0): TPS, MSPT, the player's OWN ping and
 * the number of players visible to this player. The server owner can switch each value off; the server then does not send
 * it. An unknown {@link Measure} always has a reason: {@link #isOff} or {@link #unavailable}.
 *
 * @param visiblePlayers players this player can see, this player included; hidden players are not counted and not mentioned
 * @param off            names of switched-off values: {@code tps, mspt, ping, players}
 * @param unavailable    name -&gt; reason of values the server could not determine
 */
public record PublicStatus(Measure tps, Measure mspt, Measure pingMs, Measure visiblePlayers, Set<String> off, Map<String, String> unavailable) {
    public PublicStatus {
        off = Set.copyOf(off);
        unavailable = Map.copyOf(unavailable);
    }

    public boolean isOff(String value) { return off.contains(value); }
}
