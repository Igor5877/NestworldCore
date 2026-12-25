package net.nestworld.inspector.sdk.model;

/**
 * One telemetry event (INS-013): GC, GC_OLD, SAVE, GENERATION, QUARANTINE, LOAD_PEAK, FAULT, HANG, INCIDENT, SPLIT, MERGE.
 * SDK 0.3.0.
 */
public record TelemetryEvent(long timeMillis, String kind, String component, Measure value, String text) {}
