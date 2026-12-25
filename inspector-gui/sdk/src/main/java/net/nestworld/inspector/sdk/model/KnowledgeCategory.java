package net.nestworld.inspector.sdk.model;

/**
 * A knowledge category (since SDK 0.2.0).
 *
 * @param id     stable id (e.g. {@code performance})
 * @param title  in the requested locale (falls back to en_us)
 * @param packId pack that declares it
 * @param articles number of articles of this category the user can see
 */
public record KnowledgeCategory(String id, String title, String packId, int articles) {}
