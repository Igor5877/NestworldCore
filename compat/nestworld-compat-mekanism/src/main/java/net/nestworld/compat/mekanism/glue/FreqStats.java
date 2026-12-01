package net.nestworld.compat.mekanism.glue;

import java.util.concurrent.atomic.LongAdder;

/**
 * MEK-COST-001 flags and counters. Deliberately free of Mekanism and Minecraft types: the mixin plugin reads it
 * before the targets are transformed and must not trigger class loading of them (see FreqTick for the hot path).
 */
public final class FreqStats {
    public static final boolean REQUESTED = Boolean.getBoolean("nestworld.compatMek.frequencyTickFast");
    public static final int VERIFY_EVERY = Math.max(0, Integer.getInteger("nestworld.compatMek.frequencyTickVerify", 0));
    /** TEST-ONLY negative control: track(..) does not mark the tile (the fast path then ignores that invalidation) */
    public static final boolean TEST_IGNORE_TRACK = Boolean.getBoolean("nestworld.compatMek.testIgnoreTrack");
    /** false: verify detects only through the before/after state comparison (used with the negative control) */
    public static final boolean VERIFY_INVARIANT = !"false".equals(System.getProperty("nestworld.compatMek.frequencyTickVerifyInvariant"));

    static volatile String state = "OFF";
    static volatile String reason = "-";
    /** set once after the first verify mismatch: every later call runs the original */
    public static volatile boolean disabled;

    // Per-thread striped plain counters (one 128-byte stripe per thread-id slot, no atomics on the hot path).
    // Exact unless two ticking threads share a slot (thread id mod 64); then increments can be lost (diagnostic only).
    static final int SLOTS = 64, STRIDE = 16, FAST = 0, PASS = 1;
    static final long[] COUNTS = new long[SLOTS * STRIDE];
    public static final LongAdder VERIFIED = new LongAdder();
    public static final LongAdder MISMATCHES = new LongAdder();
    static final LongAdder LOGGED = new LongAdder();

    private FreqStats() {
    }

    static void configure(String newState, String newReason) {
        state = newState;
        reason = newReason;
    }

    public static String report() {
        long fast = 0, pass = 0;
        for (int i = 0; i < SLOTS; i++) {
            fast += COUNTS[i * STRIDE + FAST];
            pass += COUNTS[i * STRIDE + PASS];
        }
        return "frequencyTick=" + (disabled ? "AUTO_DISABLED" : state) + " reason=" + reason + " calls=" + (fast + pass)
                + " fastExits=" + fast + " passes=" + pass + " verified=" + VERIFIED.sum() + " mismatches=" + MISMATCHES.sum()
                + " verifyEvery=" + VERIFY_EVERY + (TEST_IGNORE_TRACK ? " TEST_IGNORE_TRACK=true" : "")
                + (VERIFY_INVARIANT ? "" : " verifyInvariant=false");
    }
}
