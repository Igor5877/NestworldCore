package net.nestworld.modapi.domain;

/**
 * One single-writer unit of a mod (AE2: a grid; Mekanism: a dependency island) in a {@link KeyedDomainHandle}.
 * Obtained from {@link KeyedDomainHandle#key(Object)}; callers keep the key instead of looking it up per call.
 *
 * <p>Contract (docs/contracts/ExecutionDomainPrimitive.md v2, "Keyed domains"): the identity passed to
 * {@code key(identity)} is compared by {@code ==} and held weakly; the key itself carries Core's per-key state
 * (queue counters, claims, demotion). A key never moves to another handle.
 *
 * <p>Threading: immutable from the caller's point of view; every method is safe on any thread.
 */
public interface DomainKey {
    /** The handle name this key belongs to (e.g. "ae2"). */
    String handleName();

    /** The identity object, or null once it has been garbage-collected. */
    Object identity();

    /** True once a job of this key failed: from then on {@code submit} returns false for it (fallback to MAIN). */
    boolean demoted();
}
