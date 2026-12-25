package net.nestworld.inspector.sdk.model;

/**
 * A search hit in the knowledge base.
 *
 * @param summary one-paragraph summary ("" when none) — since SDK 0.2.0
 * @param packId  knowledge pack id ("" for demo data) — since SDK 0.2.0
 */
public record ArticleSummary(String id, String locale, String title, String category, int version, String summary, String packId) {
    public ArticleSummary {
        summary = summary == null ? "" : summary;
        packId = packId == null ? "" : packId;
    }

    /** SDK 0.1.0 constructor (kept for compatibility). */
    public ArticleSummary(String id, String locale, String title, String category, int version) {
        this(id, locale, title, category, version, "", "");
    }
}
