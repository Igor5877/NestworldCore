package net.nestworld.compat.ae2.glue;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.util.concurrent.atomic.LongAdder;

/**
 * AE2-PARALLEL-001: extra MAIN service point for synchronous domain calls ({@code ExecutionDomains.serviceMainCalls}, a
 * public Core entry point that is a no-op unless MAIN, outside any lease/serviced call, with queued calls). Called after
 * every block-entity tick; the expensive part runs only while a worker is actually parked (queue non-empty), checked by
 * Core itself. Counts how many BE ticks found pending calls.
 */
public final class BeLoopService {
    public static final boolean ON = Boolean.getBoolean("nestworld.compatAe2.beLoopService");
    private static final MethodHandle SERVICE, PENDING;
    static final LongAdder serviced = new LongAdder();
    static {
        MethodHandle s = null, p = null;
        try {
            Class<?> ed = Class.forName("net.nestworld.region.ExecutionDomains", true, BeLoopService.class.getClassLoader());
            s = MethodHandles.publicLookup().findStatic(ed, "serviceMainCalls", MethodType.methodType(void.class));
            try { p = MethodHandles.publicLookup().findStatic(ed, "mainCallsPending", MethodType.methodType(boolean.class)); }
            catch (Throwable none) { p = null; }
        } catch (Throwable t) {
            Ae2Compat.LOG.warn("[nestworld-compat-ae2] BE-LOOP-SERVICE: Core ExecutionDomains.serviceMainCalls absent — off");
        }
        SERVICE = s; PENDING = p;
    }

    private BeLoopService() { }

    public static void afterBeTick() {
        if (SERVICE == null) return;   // Core checks queue-empty first, then MAIN / lease / nesting
        try {
            SERVICE.invokeExact();
        } catch (Throwable t) {
            Ae2Compat.LOG.error("[nestworld-compat-ae2] BE-LOOP-SERVICE failed", t);
        }
    }

    public static String summary() { return "beLoopService " + (ON ? (SERVICE != null ? "ON" : "UNAVAILABLE") : "OFF (flag)"); }
}
