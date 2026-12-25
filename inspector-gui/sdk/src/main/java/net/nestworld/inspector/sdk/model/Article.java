package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * A knowledge article (INS-014). Blocks only — no code, no automatic command execution, no external download.
 *
 * @param id       stable id (e.g. {@code core.tps-mspt})
 * @param locale   uk_ua or en_us (falls back to en_us)
 * @param version  article version
 * @param hash     content hash (sync by version + hash)
 * @param summary  one-paragraph summary ("" when none) — since SDK 0.2.0
 * @param related  ids of related articles (may name articles the current user cannot see) — since SDK 0.2.0
 * @param packId   knowledge pack the article comes from ("" for demo data) — since SDK 0.2.0
 */
public record Article(String id, String locale, String title, String category, int version, String hash, List<Block> blocks,
                      List<String> synonyms, String summary, List<String> related, String packId) {
    public Article {
        blocks = List.copyOf(blocks);
        synonyms = List.copyOf(synonyms);
        summary = summary == null ? "" : summary;
        related = related == null ? List.of() : List.copyOf(related);
        packId = packId == null ? "" : packId;
    }

    /** SDK 0.1.0 constructor (kept for compatibility). */
    public Article(String id, String locale, String title, String category, int version, String hash, List<Block> blocks,
                   List<String> synonyms) {
        this(id, locale, title, category, version, hash, blocks, synonyms, "", List.of(), "");
    }

    /**
     * Content blocks. New block kinds may be added in MINOR versions: render unknown kinds as nothing (use
     * {@code instanceof} chains with a final fallback, not an exhaustive switch).
     */
    public sealed interface Block permits Text, Image, Metric, Steps, Link, ActionRef, Command, Table, Comparison, Telemetry {}

    /** Plain text with a small markdown subset (paragraphs, **bold**, *italic*, lists, `code`); never HTML or images. */
    public record Text(String markdown) implements Block {}

    /** An image fetched on demand with {@code knowledge().getImage(ref)}. */
    public record Image(ImageRef ref, String caption) implements Block {}

    /** Live metric reference (the GUI may show the current value of {@code metricId}). */
    public record Metric(String metricId, String normalRange, String explanation) implements Block {}

    public record Steps(List<String> steps) implements Block {
        public Steps {
            steps = List.copyOf(steps);
        }
    }

    public record Link(String articleId, String title) implements Block {}

    /** An action the reader may start (never started automatically; needs its own permission and preview). */
    public record ActionRef(String actionId, String label) implements Block {}

    /** An example command (shown, never run automatically). */
    public record Command(String syntax, String explanation) implements Block {}

    /** A table of text cells (since SDK 0.2.0). */
    public record Table(List<String> columns, List<List<String>> rows, String caption) implements Block {
        public Table {
            columns = List.copyOf(columns);
            rows = rows.stream().map(List::copyOf).toList();
            caption = caption == null ? "" : caption;
        }
    }

    /** Normal vs problem side by side; images optional (null) (since SDK 0.2.0). */
    public record Comparison(String title, String normalText, ImageRef normalImage, String problemText, ImageRef problemImage)
            implements Block {}

    /**
     * An example telemetry series (static numbers written by the author, NOT live data): samples as [seconds, value]
     * (since SDK 0.2.0).
     */
    public record Telemetry(String metricId, String unit, List<double[]> samples, String caption) implements Block {
        public Telemetry {
            samples = samples.stream().map(double[]::clone).toList();
            caption = caption == null ? "" : caption;
        }
    }
}
