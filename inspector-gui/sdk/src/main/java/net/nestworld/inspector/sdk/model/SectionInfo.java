package net.nestworld.inspector.sdk.model;

/**
 * One server section this user may read (protocol v3 catalog; a forbidden section is not listed). Added in SDK 0.2.0.
 *
 * @param personal the content depends on who asks (ownership); invalidated on every ownership change
 */
public record SectionInfo(String id, int version, Permission permission, boolean subscribable, int cost, long minPeriodMillis, boolean personal) {}
