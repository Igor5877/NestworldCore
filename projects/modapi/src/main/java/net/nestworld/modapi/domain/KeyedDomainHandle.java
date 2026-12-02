package net.nestworld.modapi.domain;

import java.util.Set;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.level.Level;

/**
 * Keyed execution domain (docs/contracts/ExecutionDomainPrimitive.md v2 "Keyed domains"; rationale
 * docs/contracts/ExecutionDomainKeyed.md). Obtain via {@link NestWorldDomains#openKeyed}. INTERNAL-FIRST, not frozen
 * public Mod API.
 *
 * <p><b>Responsibility:</b> run jobs of many independent single-writer units ({@link DomainKey keys}) in parallel on
 * ONE shared bounded Core pool, serialising the jobs of each key (and of keys coupled into one group).
 *
 * <p><b>Guarantees (NestWorld Core peer):</b>
 * <ul>
 *   <li>I1 one group never runs on two threads at once (so one key never does);</li>
 *   <li>I2 claims are disjoint over all keys of all handles (and the serial handles); a conflicting claim is refused at
 *       the barrier and counted;</li>
 *   <li>I3 a job reaches live block entities only at positions claimed by its own GROUP — any other live access returns
 *       no block entity and is counted ({@code keyedForeignBeAccess}, must be 0); chunk reads see MAIN's published
 *       snapshot; world writes go to Core's typed world-op queue (applied by MAIN in request order), except neighbour
 *       notifications whose every affected block entity belongs to the current group, which run inline;</li>
 *   <li>I4 FIFO per key; within a group, jobs run in submission order across its keys; no order between groups;</li>
 *   <li>G1 MAIN does not start the block-entity phase, chunk tasks, save or stop of a level while a keyed job touching it
 *       is queued or running;</li>
 *   <li>G3 MAIN holds no Core lock while awaiting; a job never waits for another group;</li>
 *   <li>G4 fallback: no Core, keyed domains disabled ({@code -Dnestworld.domains.keyed=false}), demoted key or a
 *       non-MAIN submit ⇒ {@code submit} returns false and the caller runs the job inline.</li>
 * </ul>
 * <b>Does NOT:</b> protect the mod's own shared state between keys; order jobs of different groups; retry a failed job.
 *
 * <p><b>Barrier:</b> claim/release/couple/uncouple requests take effect at {@link #awaitAll()} (MAIN, every keyed job of
 * every handle finished); the published ownership snapshot is one epoch for all keys; groups merge/split only there.
 *
 * <p><b>Failure:</b> a job exception is contained and logged; the key is DEMOTED (its claims and couplings are dropped at
 * the next barrier, {@code submit} returns false from then on). Jobs already queued for it still run once. Never
 * retried. Other groups are unaffected.
 *
 * <p><b>Stock Forge:</b> {@link NestWorldDomains#openKeyed} returns an inline handle: {@code submit} is always false,
 * claims and coupling are no-ops, {@code owns} is always false.
 */
public interface KeyedDomainHandle {
    /** Any thread. The key for {@code identity} (compared by {@code ==}, held weakly); the same key while it lives. */
    DomainKey key(Object identity);

    /**
     * MAIN only. Queue {@code job} for {@code key}. {@code touchedLevels}: every level the job reads or writes. Returns
     * false when NOT queued (no Core, disabled, demoted key, not MAIN, empty levels) — the caller then runs it inline now.
     */
    boolean submit(DomainKey key, Set<ResourceKey<Level>> touchedLevels, Runnable job);

    /** MAIN only. Request ownership of block entities at {@code positions} (each expected of {@code beTypeIds[i]}) for
     *  {@code key}; effective at the next {@link #awaitAll()} barrier, refused there if any other owner holds it. */
    void claim(DomainKey key, ResourceKey<Level> level, long[] positions, String[] beTypeIds);

    /** MAIN only. Give positions back (effective at the next barrier). */
    void release(DomainKey key, ResourceKey<Level> level, long[] positions);

    /** Any thread. Does {@code key} own {@code pos} in the currently published snapshot? */
    boolean owns(DomainKey key, ResourceKey<Level> level, long pos);

    /** MAIN only. Serialise {@code key} with whichever key owns {@code pos} at the next barrier (refused + counted if
     *  nobody owns it then). Coupled keys keep their own claims and stats but never run concurrently. */
    void couple(DomainKey key, ResourceKey<Level> level, long pos);

    /** MAIN only. Remove a coupling made by {@link #couple} (next barrier). */
    void uncouple(DomainKey key, ResourceKey<Level> level, long pos);

    /** Any thread. The key whose job is running on the current thread (any keyed handle), else null. */
    DomainKey currentKey();

    /** Any thread. True while the current thread runs a job of THIS handle. */
    boolean isDomainThread();

    /** MAIN only. Returns when every keyed job (all handles) has finished; applies pending ownership requests (barrier). */
    void awaitAll();

    /** MAIN only. Returns when no keyed job touching {@code level} is queued or running. No ownership change. */
    void awaitLevel(ResourceKey<Level> level);

    /** MAIN only. Returns when no job of {@code key} is queued or running. No ownership change. */
    void awaitKey(DomainKey key);

    /** Any thread. {@code hook} runs on the job's thread right before every job of {@code key} (null removes it). */
    void onJobStart(DomainKey key, Runnable hook);

    /** One-line telemetry. */
    String stats();
}
