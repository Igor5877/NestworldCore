package net.nestworld.inspector.sdk.world;

import java.util.List;
import net.nestworld.inspector.sdk.model.Measure;

/**
 * A machine, group or network for highlighting and drill-down (INS-025). Separates who OWNS the resource
 * ({@code resourceOwner}, e.g. region 7's domain), who RUNS it now ({@code currentExecutor}, null when sleeping /
 * waiting / quarantined), the LAST FINISHED run, and WAITING. Work that moves between worker threads is reported as
 * {@code migrations} and {@code distribution} — never pinned to one fictitious thread.
 *
 * @param blocks       positions (block coordinates) — at most the request's limit, inside the visible area when given
 * @param boxes        bounding volumes for large objects (minX,minY,minZ,maxX,maxY,maxZ)
 * @param truncated    true when not every block is listed ({@code totalBlocks} says how many exist)
 * @param state        RUNNING, WAITING, SLEEP, QUARANTINE, IDLE, UNKNOWN
 * @param measured     measured time per tick over {@code intervalSeconds}
 * @param mode         REGION, MAIN, PARALLEL, SLEEP, QUARANTINE, UNKNOWN
 * @param domain       execution domain id (e.g. "region:overworld#7", "main", "ae2-grid:alpha")
 * @param pool         worker pool name or ""
 */
public record WorldObject(WorldObjectRef ref, String dimension, List<int[]> blocks, List<int[]> boxes, boolean truncated, int totalBlocks,
                          String machineId, String networkId, String groupId, int regionId, String state, Measure measured, int intervalSeconds,
                          String mode, String domain, String pool, String resourceOwner, ExecutorRef currentExecutor, Run lastFinishedRun,
                          long waitingSinceMillis, List<Share> distribution, List<Migration> migrations, long lastObservedTick,
                          long lastObservedMillis) {
    /** A finished run. */
    public record Run(ExecutorRef executor, long tick, long endMillis, Measure duration) {}

    /** Share of the work done by one executor over the interval (parallel networks). */
    public record Share(ExecutorRef executor, Measure time, Measure share) {}

    /** The work moved from one executor to another at a tick. */
    public record Migration(long tick, long millis, ExecutorRef from, ExecutorRef to, String reason) {}

    public WorldObject {
        blocks = List.copyOf(blocks);
        boxes = List.copyOf(boxes);
        distribution = List.copyOf(distribution);
        migrations = List.copyOf(migrations);
    }
}
