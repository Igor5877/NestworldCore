package net.nestworld.inspector.sdk.model;

import java.util.Set;

/**
 * What the server says this user may do. Always re-checked by the server per request; the SDK uses it only to hide
 * what would be refused anyway.
 *
 * @param playerName      the user's own name (may be shown to the user)
 * @param profile         derived profile
 * @param opLevel         vanilla op level when the source is a NestWorld server (-1 unknown / demo)
 * @param permissions     granted permissions
 * @param ownershipScopes ownership scopes the server can resolve for this user (empty = no OwnershipProvider:
 *                        private per-owner data is denied)
 * @param revision        bumps on every permission change
 * @param derivation      how the profile was derived (e.g. "op level 4 (Core protocol v2)") — for the GUI's info line
 */
public record AccessProfile(String playerName, Profile profile, int opLevel, Set<Permission> permissions,
                            Set<OwnershipScope> ownershipScopes, long revision, String derivation) {
    public AccessProfile {
        permissions = Set.copyOf(permissions);
        ownershipScopes = Set.copyOf(ownershipScopes);
    }

    public boolean has(Permission p) { return permissions.contains(p); }
}
