package net.nestworld.compat.ae2.glue;

import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;

/**
 * 0.10.10 TRANSIT-ADOPT (bus transit, model A flags only): per-session state of every transit record id that has an NBT copy.
 * Until 0.10.9 a single "claimed" set was used: {@code write} added the id, and {@code adoptLoaded} dropped any loaded id
 * already in the set as a duplicate. A record sealed into the NBT on a clean chunk unload (memory copy cleared) and loaded
 * again in the SAME JVM was therefore dropped — the only valid copy discarded (loss; code reading, see §11).
 * States: LIVE (a memory record owns the resources; an NBT copy may exist) → SEALED (clean unload: the NBT owns them, no
 * memory copy) → ADOPTED (a load took the sealed copy; the memory record owns them again) → LIVE (written again) …
 * Adopt only from SEALED or from an id unknown in this session (first load after a restart). LIVE / ADOPTED ⇒ a stale or
 * second copy ⇒ dropped (dedup). Kill switch (0.10.9 set semantics, regression-test negative control):
 * {@code -Dnestworld.compatAe2.transitAdoptStates=false}. Pure Java (unit-tested).
 */
public final class TransitIds {
    public enum S { LIVE, SEALED, ADOPTED }

    public static final boolean STATES = !"false".equals(System.getProperty("nestworld.compatAe2.transitAdoptStates"));
    private final ConcurrentHashMap<Long, S> ids = new ConcurrentHashMap<>();
    public final LongAdder adoptedSealed = new LongAdder(), adoptedUnknown = new LongAdder(), droppedLive = new LongAdder(),
            droppedAdopted = new LongAdder();
    private final boolean states;

    public TransitIds(boolean states) { this.states = states; }

    public boolean known(long id) { return ids.containsKey(id); }

    /** An in-memory record was written to NBT. */
    public void written(long id) { ids.put(id, S.LIVE); }

    /** Clean unload: the NBT owns the record's resources, the memory copy is gone. */
    public void sealed(long id) { if (states) ids.put(id, S.SEALED); }

    /** A loaded NBT copy: true ⇒ adopt it (it is the only valid copy); false ⇒ drop (duplicate / stale). */
    public boolean adopt(long id) {
        if (!states) return ids.putIfAbsent(id, S.LIVE) == null;   // 0.10.9 behaviour
        boolean[] ok = new boolean[1];
        ids.compute(id, (k, v) -> {
            if (v == null) { adoptedUnknown.increment(); ok[0] = true; return S.ADOPTED; }
            if (v == S.SEALED) { adoptedSealed.increment(); ok[0] = true; return S.ADOPTED; }
            if (v == S.LIVE) droppedLive.increment(); else droppedAdopted.increment();
            return v;
        });
        return ok[0];
    }

    public S state(long id) { return ids.get(id); }

    public void clear() { ids.clear(); }

    public String status() {
        return "adopt{states=" + states + " adoptedSealed=" + adoptedSealed.sum() + " adoptedUnknown=" + adoptedUnknown.sum()
                + " droppedLive=" + droppedLive.sum() + " droppedAdopted=" + droppedAdopted.sum() + "}";
    }
}
