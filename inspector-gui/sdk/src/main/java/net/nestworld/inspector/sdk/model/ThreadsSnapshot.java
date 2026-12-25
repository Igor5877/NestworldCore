package net.nestworld.inspector.sdk.model;

import java.util.List;
import java.util.Map;

/**
 * Threads of the Core (INS-009 "threads", section {@code core.threads}, VIEW_EXECUTORS — server-wide thread data is
 * administrator data). CPU numbers are deltas between two requests: the first answer after a pause says "warming"
 * (unknown, never 0). Blocked/waited TIMES need JVM contention monitoring: {@code contention} says whether it is on.
 * SDK 0.3.0.
 *
 * @param mainWaits  wait kind → what MAIN waited for (barrier.* per region phase, freeRunningBackpressure, domainAwait,
 *                   keyedPhaseEnd, ...); kinds the Core cannot measure are listed in {@code notMeasured}
 */
public record ThreadsSnapshot(List<ThreadSample> threads, Map<String, GroupStats> groups, Map<String, Integer> states,
                              Map<String, WaitInfo> mainWaits, Map<String, String> notMeasured, List<DomainInfo> domains,
                              Map<String, Long> keyed, Measure windowMs, String contention) {
    public ThreadsSnapshot {
        threads = List.copyOf(threads);
        groups = Map.copyOf(groups);
        states = Map.copyOf(states);
        mainWaits = Map.copyOf(mainWaits);
        notMeasured = Map.copyOf(notMeasured);
        domains = List.copyOf(domains);
        keyed = Map.copyOf(keyed);
    }

    /**
     * One thread. {@code state}: RUNNING, WAITING_FOR_WORK, WAITING_ON_LATCH, PARKED, BLOCKED_ON_MONITOR, SLEEPING,
     * IO_OR_NATIVE, UNKNOWN. {@code intervals}: the last ≤ 30 windows for a thread timeline.
     */
    public record ThreadSample(String id, String name, String group, String state, String jvmState, String lock, String lockOwner, Measure cpuMs,
                               Measure cpuPercent, int regionId, int fifoDepth, int tickDebt, List<Interval> intervals) {
        public ThreadSample {
            intervals = List.copyOf(intervals);
        }
    }

    public record Interval(long startMillis, long endMillis, double cpuMs, String state) {}

    public record GroupStats(int threads, Measure cpuMs, int busy) {}

    public record WaitInfo(Measure waitMsTotal, Measure waitMsPerSecond, long rounds, long timeouts, String meaning) {}

    /** An execution domain (generic: the name is whatever registered it; the Core knows no mod). */
    public record DomainInfo(String name, String thread, boolean alive, int pending, long jobs, long ownedJobs, long failures, long refused,
                             Measure jobMsTotal) {}
}
