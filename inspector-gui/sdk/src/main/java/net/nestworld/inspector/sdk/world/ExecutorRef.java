package net.nestworld.inspector.sdk.world;

/** A thread that ran / runs work: stable id and its current name (names may be reused, ids not). */
public record ExecutorRef(String id, String name, String pool) {}
