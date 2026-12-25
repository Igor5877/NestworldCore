package net.nestworld.inspector.sdk.model;

/**
 * Granular server-side permissions (INS-023). The GUI mode never grants any of these: they come from the server
 * (network) or from the demo profile (demo).
 */
public enum Permission {
    /** Own profile, ping, help, favourites, local history: every player. */
    VIEW_SELF,
    /** Server-wide general numbers the server allows players to see (TPS, player count). */
    VIEW_PUBLIC_METRICS,
    /** Statistics of the user's own base / chunks / machines (needs confirmed ownership). */
    VIEW_OWN_MACHINES,
    /** Team machines (needs team membership from an OwnershipProvider). */
    VIEW_TEAM_MACHINES,
    /** Full server overview, regions, dimensions (Core: op 2). */
    VIEW_SERVER,
    /** Positions of other players (Core: op 2). */
    VIEW_PLAYER_POSITIONS,
    /** All machines of all players, mod/type cost (Core: op 2). */
    VIEW_ALL_MACHINES,
    /** Settings list (Core: op 2). */
    VIEW_SETTINGS,
    /** Change settings (Core: op 4). */
    CHANGE_SETTINGS,
    /** Session pin of a mod namespace (Core: op 4). */
    PIN_SESSION,
    /** Typed position pin (Core: op 4). */
    PIN_POSITION,
    /** Quarantine actions, e.g. resume a quarantined source (Core: op 4). Since SDK 0.2.0. */
    MANAGE_QUARANTINE,
    /** Server-wide threads / executors / task manager (INS-034; separate administrative right). */
    VIEW_EXECUTORS,
    /** Per-segment network profiles (INS-028; separate administrative right). */
    VIEW_NETWORK_PROFILES,
    /** Admin journals, audit log (not served in P0). */
    VIEW_ADMIN_LOGS,
    /** Developer tools: stack traces, internal infrastructure (not served in P0). */
    DEVELOPER_TOOLS
}
