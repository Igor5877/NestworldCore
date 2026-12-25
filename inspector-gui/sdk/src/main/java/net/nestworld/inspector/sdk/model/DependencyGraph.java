package net.nestworld.inspector.sdk.model;

import java.util.List;
import java.util.Map;

/**
 * One page of the MAIN-DEPS dependency graph (INS-009). Nodes = applied groups (positions are not listed, bounds
 * only). Edges carry a type and whether they are ACTIVE (serialized_with, shared_resource) or POTENTIAL (contact,
 * survey-observed between block-entity TYPES). SDK 0.3.0.
 */
public record DependencyGraph(List<Node> nodes, List<Edge> edges, List<Edge> potential, int page, int size, int total, boolean hasNext,
                              boolean edgesTruncated) {
    public DependencyGraph {
        nodes = List.copyOf(nodes);
        edges = List.copyOf(edges);
        potential = List.copyOf(potential);
    }

    /** A group. {@code bounds} = {minX,minY,minZ,maxX,maxY,maxZ} (empty when unknown); {@code share} of all group time. */
    public record Node(String id, String provider, String dimension, String state, String reason, int positions, int workers, int[] bounds,
                       Map<String, Integer> types, long jobs, Measure ms, long tickFailures, long stockPhases, Measure share) {
        public Node {
            types = Map.copyOf(types);
        }
    }

    /** {@code owner} = the declared writer of a shared resource ("" unknown); {@code observations} for contact edges. */
    public record Edge(String from, String to, String type, boolean active, String resource, String owner, long observations) {}
}
