package net.nestworld.inspector.sdk.world;

import net.nestworld.inspector.sdk.model.Measure;

/**
 * A thread / worker (INS-034, INS-009 timeline source). Administrator data (VIEW_EXECUTORS).
 *
 * @param kind    MAIN, REGION, POOL_WORKER, WORLDGEN, IO, NETWORK, DOMAIN, OTHER
 * @param state   RUNNING, IDLE, WAITING, BLOCKED, UNKNOWN; {@code idleReason} explains IDLE/WAITING when known ("UNKNOWN" otherwise)
 * @param busy    share of wall time busy over the interval (0..1)
 * @param cpu     CPU time per second (ms/s) when the JVM reports thread CPU time, else unknown
 */
public record ExecutorInfo(ExecutorRef ref, String kind, String state, String idleReason, Measure busy, Measure cpu, int queueDepth,
                           WorldObjectRef currentTask, int intervalSeconds) {}
