package net.nestworld.inspector.sdk.api;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/** Articles with images. Articles never run code or commands and never download from outside. */
public final class KnowledgeApi {
    private final Inspector in;

    public KnowledgeApi(Inspector in) { this.in = in; }

    /** @param locale uk_ua or en_us (falls back to en_us) */
    public CompletableFuture<Result<Article>> getArticle(String id, String locale) { return in.request(new Request.ArticleOf(id, locale)); }

    public CompletableFuture<Result<List<ArticleSummary>>> search(String text, String locale) { return in.request(new Request.ArticleSearch(text, locale)); }

    /** Categories with the number of articles this user can see (since SDK 0.2.0). */
    public CompletableFuture<Result<List<KnowledgeCategory>>> getCategories(String locale) { return in.request(new Request.ArticleCategories(locale)); }

    /** Validated PNG bytes (signature, size and dimension limits checked by the SDK). */
    public CompletableFuture<Result<byte[]>> getImage(ImageRef ref) { return in.request(new Request.Image(ref)); }
}
