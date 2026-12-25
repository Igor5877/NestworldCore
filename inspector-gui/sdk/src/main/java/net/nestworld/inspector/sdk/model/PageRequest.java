package net.nestworld.inspector.sdk.model;

/**
 * Pagination: an opaque cursor from the previous {@link Page} (null = first page) and a page size.
 *
 * @param cursor opaque, null for the first page
 * @param limit  1..{@link #MAX_LIMIT}
 */
public record PageRequest(String cursor, int limit) {
    public static final int MAX_LIMIT = 500;

    public PageRequest {
        if (limit < 1 || limit > MAX_LIMIT) throw new IllegalArgumentException("limit 1.." + MAX_LIMIT + ": " + limit);
    }

    public static PageRequest first(int limit) { return new PageRequest(null, limit); }

    public PageRequest next(Page<?> page) { return new PageRequest(page.nextCursor(), limit); }
}
