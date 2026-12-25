package net.nestworld.inspector.sdk.model;

import java.util.Map;

/**
 * Raw data of a server section the SDK has no typed model for yet (protocol v3), so a new server section can be read
 * without an SDK update. Values are plain Java: String, Number, Boolean-as-number, Map, List, int[]/long[]/byte[].
 * Added in SDK 0.2.0.
 *
 * @param revision stream revision (subscriptions) or -1 (one-off request)
 */
public record SectionData(String sectionId, int version, Map<String, Object> data, long revision) {
    public SectionData {
        data = Map.copyOf(data);
    }
}
