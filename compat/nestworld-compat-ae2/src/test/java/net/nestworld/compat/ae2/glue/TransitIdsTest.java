package net.nestworld.compat.ae2.glue;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

/** 0.10.10 TRANSIT-ADOPT regression: a record sealed into the NBT on unload and reloaded in the SAME JVM is adopted once. */
class TransitIdsTest {
    @Test
    void sealedRecordReloadedInSameJvmIsAdoptedOnce() {
        TransitIds t = new TransitIds(true);
        t.written(7);                 // save while the memory record lives
        t.sealed(7);                  // clean unload: NBT owns it, memory cleared
        assertTrue(t.adopt(7), "the sealed copy is the only valid one: adopt");
        assertFalse(t.adopt(7), "second load of the same copy (double load): drop");
    }

    @Test
    void liveRecordCopyIsDropped() {
        TransitIds t = new TransitIds(true);
        t.written(8);                 // memory record still lives (dirty unload / not unloaded)
        assertFalse(t.adopt(8), "a stale NBT copy while the memory record owns the resources: drop (no dupe)");
    }

    @Test
    void unknownIdAfterRestartIsAdopted() {
        TransitIds t = new TransitIds(true);
        assertTrue(t.adopt(9), "new JVM: first load adopts");
        assertFalse(t.adopt(9));
        t.written(9);                 // adopted record saved again, unloaded cleanly, reloaded
        t.sealed(9);
        assertTrue(t.adopt(9));
    }

    @Test
    void negativeControlOldSetSemanticsLosesTheSealedCopy() {
        TransitIds old = new TransitIds(false);   // 0.10.9: one claimed set
        old.written(7);
        old.sealed(7);
        assertFalse(old.adopt(7), "0.10.9 drops the only valid copy (the loss this release fixes)");
    }
}
