package net.nestworld.inspector.sdk.spi;

import java.util.Optional;
import java.util.Set;
import net.nestworld.inspector.sdk.model.OwnershipScope;

/**
 * Ownership SPI (INS-023) for adapters of islands, claims and player teams. The SERVER implements it (Core adapter
 * modules, P1); the DemoProvider implements it locally. Contract:
 * <ul>
 *   <li>{@code Optional.empty()} = ownership undefined ⇒ private data (coordinates, inventories, networks, activity) is
 *       denied to everyone except holders of a SERVER-scope permission;</li>
 *   <li>a simulation region border never defines an owner (REGION scope only groups data an owner already may see);</li>
 *   <li>answers are cheap and side-effect free; they may be cached by the caller only until the next
 *       {@link #revision()} change (membership or claim change ⇒ revision bump ⇒ caller re-checks open subscriptions);</li>
 *   <li>no provider installed ⇒ every private query is denied ("ownership unknown").</li>
 * </ul>
 */
public interface OwnershipProvider {
    /** Stable provider id (e.g. "demo", "ftbchunks", "skyblock-islands"). */
    String id();

    /** Scopes this provider can resolve. */
    Set<OwnershipScope> scopes();

    /** Owner of the block at a position; empty = undefined. */
    Optional<Owner> ownerAt(String dimension, int x, int y, int z);

    /** Teams (or islands) the player belongs to now. */
    Set<String> groupsOf(String playerId);

    /** Bumps whenever membership or ownership changes. */
    long revision();

    /**
     * An owner.
     *
     * @param kind PLAYER, TEAM, ISLAND or CLAIM
     * @param id   stable id (player UUID / team id / island id / claim id)
     * @param members player ids that count as owners (for TEAM/ISLAND/CLAIM); for PLAYER the player itself
     */
    record Owner(String kind, String id, String displayName, Set<String> members) {
        public Owner {
            members = Set.copyOf(members);
        }
    }
}
