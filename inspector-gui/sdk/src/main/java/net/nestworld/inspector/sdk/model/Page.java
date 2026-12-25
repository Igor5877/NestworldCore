package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * One page of a list.
 *
 * @param items      the items, in the requested order
 * @param nextCursor cursor of the next page, null when this is the last page
 * @param total      total number of items matching the filter, -1 when the source does not know it
 */
public record Page<T>(List<T> items, String nextCursor, long total) {
    public Page {
        items = List.copyOf(items);
    }

    public boolean hasNext() { return nextCursor != null; }
}
