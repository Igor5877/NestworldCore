package net.nestworld.inspector.sdk.model;

/**
 * A machine (block entity) or an aggregate row of machines.
 *
 * @param id         stable id: individual "dim@x,y,z", aggregate "type:<id>" / "mod:<ns>"
 * @param kind       INDIVIDUAL, TYPE or MOD
 * @param type       block-entity type id ("" for MOD rows)
 * @param mod        mod namespace
 * @param dimension  null for aggregates
 * @param count      machines represented (1 for INDIVIDUAL; -1 unknown)
 * @param msPerTick  average cost per tick (unknown when not measured)
 * @param share      share of the MAIN tick, 0..1, unknown when no denominator
 * @param mode       execution mode ("REGION", "MAIN", "SLEEP", "QUARANTINE", "UNKNOWN")
 * @param owner      owner name ONLY when the user may see it (own / team machine), else null
 * @param shared     true when the machine belongs to the user's team (shared) rather than the user alone
 */
public record MachineSummary(String id, Kind kind, String type, String mod, String dimension, int x, int y, int z, long count,
                             Measure msPerTick, Measure share, String mode, String owner, boolean shared, Health health) {
    /** INDIVIDUAL, TYPE, MOD; SDK 0.3.0 adds DIMENSION, REGION, CHUNK (all-thread decayed chunk cost) and GROUP (MAIN-DEPS group). */
    public enum Kind { INDIVIDUAL, TYPE, MOD, DIMENSION, REGION, CHUNK, GROUP }
}
