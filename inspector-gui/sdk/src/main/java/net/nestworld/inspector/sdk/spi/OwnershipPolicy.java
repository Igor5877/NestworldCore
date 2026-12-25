package net.nestworld.inspector.sdk.spi;

import java.util.Optional;
import net.nestworld.inspector.sdk.model.AccessProfile;
import net.nestworld.inspector.sdk.model.Permission;

/**
 * The visibility rule for per-owner (private) data, shared by the demo and (P1) the server. Pure.
 * <ol>
 *   <li>VIEW_ALL_MACHINES (staff) → visible, whatever the owner;</li>
 *   <li>owner undefined → NOT visible ("ownership unknown");</li>
 *   <li>viewer is the PLAYER owner and has VIEW_OWN_MACHINES → visible (own);</li>
 *   <li>viewer is a member of the owning TEAM/ISLAND/CLAIM and has VIEW_TEAM_MACHINES → visible (shared);</li>
 *   <li>otherwise NOT visible — including "same simulation region".</li>
 * </ol>
 */
public final class OwnershipPolicy {
    private OwnershipPolicy() {}

    public enum Visibility { ALL, OWN, SHARED, HIDDEN_UNKNOWN_OWNER, HIDDEN_FOREIGN }

    public static Visibility visibility(AccessProfile viewer, String viewerId, Optional<OwnershipProvider.Owner> owner) {
        if (viewer.has(Permission.VIEW_ALL_MACHINES)) return Visibility.ALL;
        if (owner.isEmpty()) return Visibility.HIDDEN_UNKNOWN_OWNER;
        OwnershipProvider.Owner o = owner.get();
        if ("PLAYER".equals(o.kind()) && o.id().equals(viewerId)) {
            return viewer.has(Permission.VIEW_OWN_MACHINES) ? Visibility.OWN : Visibility.HIDDEN_FOREIGN;
        }
        if (!"PLAYER".equals(o.kind()) && o.members().contains(viewerId)) {
            return viewer.has(Permission.VIEW_TEAM_MACHINES) ? Visibility.SHARED : Visibility.HIDDEN_FOREIGN;
        }
        return Visibility.HIDDEN_FOREIGN;
    }

    public static boolean visible(Visibility v) { return v == Visibility.ALL || v == Visibility.OWN || v == Visibility.SHARED; }
}
