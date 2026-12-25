package net.nestworld.inspector.sdk.model;

import java.util.EnumSet;
import java.util.Set;

/**
 * Default permission sets per profile, and the mapping from the Core's op levels (P0: the Core knows op levels only).
 * The SERVER decides; these sets describe what the Core enforces today:
 * op &lt; 2 → PLAYER (Core serves nothing to it), op 2–3 → MODERATOR (view), op 4 → ADMINISTRATOR (view + change).
 * DEVELOPER is never derived from an op level (no server-side grant exists in P0).
 */
public final class Profiles {
    private Profiles() {}

    public static Set<Permission> defaults(Profile p) {
        return switch (p) {
            case PLAYER -> EnumSet.of(Permission.VIEW_SELF, Permission.VIEW_PUBLIC_METRICS, Permission.VIEW_OWN_MACHINES,
                    Permission.VIEW_TEAM_MACHINES);
            case MODERATOR -> EnumSet.of(Permission.VIEW_SELF, Permission.VIEW_PUBLIC_METRICS, Permission.VIEW_OWN_MACHINES,
                    Permission.VIEW_TEAM_MACHINES, Permission.VIEW_SERVER, Permission.VIEW_PLAYER_POSITIONS,
                    Permission.VIEW_ALL_MACHINES, Permission.VIEW_SETTINGS);
            case ADMINISTRATOR -> {
                Set<Permission> s = defaults(Profile.MODERATOR);
                s.addAll(EnumSet.of(Permission.CHANGE_SETTINGS, Permission.PIN_SESSION, Permission.PIN_POSITION, Permission.MANAGE_QUARANTINE, Permission.VIEW_ADMIN_LOGS,
                        Permission.VIEW_EXECUTORS, Permission.VIEW_NETWORK_PROFILES));
                yield s;
            }
            case DEVELOPER -> {
                Set<Permission> s = defaults(Profile.ADMINISTRATOR);
                s.add(Permission.DEVELOPER_TOOLS);
                yield s;
            }
        };
    }

    /**
     * What the Core grants over protocol v1/v2 for an op level, exactly as enforced today
     * (InspectorServer: view = op 2, change = op 4). A player below op 2 gets NO Inspector data from the Core in P0:
     * the PLAYER profile's own-machine permissions need the ownership work of P1, so they are NOT granted here.
     */
    public static Set<Permission> fromCoreOpLevel(int op) {
        Set<Permission> s = EnumSet.of(Permission.VIEW_SELF);
        if (op >= 2) s.addAll(EnumSet.of(Permission.VIEW_PUBLIC_METRICS, Permission.VIEW_SERVER, Permission.VIEW_PLAYER_POSITIONS,
                Permission.VIEW_ALL_MACHINES, Permission.VIEW_SETTINGS));
        if (op >= 4) s.addAll(EnumSet.of(Permission.CHANGE_SETTINGS, Permission.PIN_SESSION, Permission.PIN_POSITION, Permission.VIEW_EXECUTORS,
                Permission.VIEW_NETWORK_PROFILES));
        return s;
    }

    public static Profile profileForCoreOpLevel(int op) {
        return op >= 4 ? Profile.ADMINISTRATOR : op >= 2 ? Profile.MODERATOR : Profile.PLAYER;
    }
}
