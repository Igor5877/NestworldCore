package net.nestworld.inspector.sdk.model;

/**
 * Reference to an image. Bytes are loaded on demand; the SDK validates format and size before handing them out.
 *
 * @param id     stable id (e.g. {@code core.tps-drop/graph.png})
 * @param mime   only image/png is accepted
 * @param bytes  declared size
 * @param width  declared pixels (checked against the PNG header)
 */
public record ImageRef(String id, String mime, long bytes, int width, int height, String sha256) {}
