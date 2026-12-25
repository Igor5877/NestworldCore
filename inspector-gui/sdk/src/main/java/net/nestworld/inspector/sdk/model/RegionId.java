package net.nestworld.inspector.sdk.model;

/** A region address: dimension + region id. */
public record RegionId(String dimension, int id) {
    @Override
    public String toString() { return dimension + "#" + id; }
}
