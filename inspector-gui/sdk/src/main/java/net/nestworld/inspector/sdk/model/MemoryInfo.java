package net.nestworld.inspector.sdk.model;

/**
 * Memory of the server JVM and its container (Core INSPECTOR-MEMORY-001 fields). All values MiB.
 *
 * @param afterGcHeapOnly true when {@code heapAfterGc} counts heap pools only (fixed Core); false = older Core, the
 *                        post-GC number is unreliable and the GUI should say so
 * @param afterGcAgeMs    age of {@code heapAfterGc} in ms, -1 unknown
 */
public record MemoryInfo(Measure heapUsed, Measure heapCommitted, Measure heapMax, Measure heapAfterGc, boolean afterGcHeapOnly,
                         long afterGcAgeMs, Measure nonHeapUsed, Measure processRss, Measure containerUsed, Measure containerLimit,
                         Measure containerInactiveFile, long gcCount, long oldGcCount, long gcPauseMsTotal, Health health) {
    public static MemoryInfo unknown() {
        Measure u = Measure.unknown("MiB");
        return new MemoryInfo(u, u, u, u, false, -1, u, u, u, u, u, -1, -1, -1, Health.UNKNOWN);
    }
}
