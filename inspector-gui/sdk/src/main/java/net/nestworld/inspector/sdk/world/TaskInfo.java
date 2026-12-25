package net.nestworld.inspector.sdk.world;

import java.util.List;
import net.nestworld.inspector.sdk.model.Measure;

/**
 * One task in the task manager (INS-034). Default is view only; {@code cancellable} is true only for tasks that
 * explicitly support safe cooperative cancellation (P1; nothing is cancellable in P0). Threads are never stopped.
 *
 * @param type      e.g. region-round, group, network-tick, worldgen, save, io
 * @param owner     what the task works for (region / group / network / machine)
 * @param executor  current executor, null when queued or waiting
 * @param state     QUEUED, RUNNING, WAITING, FINISHED, UNKNOWN
 * @param waitingOn ids of what it waits for (locks, other tasks), empty when none/unknown
 * @param progress  0..1 when the task reports progress, else unknown
 */
public record TaskInfo(WorldObjectRef ref, String type, WorldObjectRef owner, ExecutorRef executor, String state, Measure queued,
                       Measure duration, Measure cpu, List<String> waitingOn, List<WorldObjectRef> dependencies, Measure progress,
                       boolean cancellable) {
    public TaskInfo {
        waitingOn = List.copyOf(waitingOn);
        dependencies = List.copyOf(dependencies);
    }
}
