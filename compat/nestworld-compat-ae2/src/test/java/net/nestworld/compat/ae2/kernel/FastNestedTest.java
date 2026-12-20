package net.nestworld.compat.ae2.kernel;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

/** 0.10.11 ENERGY-FAST: the nested fast path is used exactly where the general nested entry would acquire nothing. */
class FastNestedTest {
    final DomainLock d1 = new DomainLock(), d2 = new DomainLock();

    static DomainSpec spec(DomainLock... ds) {
        return new DomainSpec() {
            public boolean topology() { return false; }
            public List<DomainLock> resolve() { return List.of(ds); }
            public boolean validate() { return true; }
        };
    }

    @Test
    void outsideASectionNoFastPath() {
        Ae2Kernel k = new Ae2Kernel(m -> { });
        assertNull(k.enterNestedHeld(d1));
    }

    @Test
    void insideASectionHoldingTheLockOneNestingLevel() throws Throwable {
        Ae2Kernel k = new Ae2Kernel(m -> { });
        List<String> log = new ArrayList<>();
        k.guarded(spec(d1), () -> {
            Object t = k.enterNestedHeld(d1);
            assertNotNull(t);
            assertTrue(k.inSection());
            k.defer(() -> log.add("deferred-in-fast"));            // M1: same section queue as a nested guarded entry
            k.exitNestedHeld(t);
            assertTrue(k.inSection());                           // back to depth 1, lock still held
            assertTrue(d1.isHeldByCurrentThread());
            log.add("body-end");
            return null;
        });
        assertFalse(k.inSection());
        assertFalse(d1.isHeldByCurrentThread());
        assertEquals(List.of("body-end", "deferred-in-fast"), log);
        assertEquals(1, k.metrics.fastNested.sum());
    }

    @Test
    void insideASectionNotHoldingTheLockGeneralPath() throws Throwable {
        Ae2Kernel k = new Ae2Kernel(m -> { });
        k.guarded(spec(d1), () -> {
            assertNull(k.enterNestedHeld(d2));                   // d2 would have to be acquired: general path
            return null;
        });
    }

    @Test
    void otherThreadsSectionIsNeverUsed() throws Throwable {
        Ae2Kernel k = new Ae2Kernel(m -> { });
        k.bindHotThread();                                       // this thread is the hot thread
        AtomicReference<Object> other = new AtomicReference<>("unset");
        k.guarded(spec(d1), () -> {
            Thread t = new Thread(() -> other.set(k.enterNestedHeld(d1)));
            t.start();
            t.join();
            return null;
        });
        assertNull(other.get());                                 // the other thread is in no section
    }

    @Test
    void noDeferredSectionExitsCleanly() throws Throwable {
        Ae2Kernel k = new Ae2Kernel(m -> { });
        for (int i = 0; i < 3; i++) k.guarded(spec(d1), () -> null);
        List<String> log = new ArrayList<>();
        k.guarded(spec(d1), () -> { k.defer(() -> log.add("n")); return null; });
        assertEquals(List.of("n"), log);
    }
}
