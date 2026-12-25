package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * All settings visible to the user.
 *
 * @param revision        global settings revision (pass as expectedRevision)
 * @param storeAvailable  whether persistent changes can be stored
 */
public record SettingsSnapshot(long revision, List<SettingInfo> settings, boolean storeAvailable, String storeReason) {
    public SettingsSnapshot {
        settings = List.copyOf(settings);
    }

    public SettingInfo get(String key) {
        for (SettingInfo s : settings) if (s.key().equals(key)) return s;
        return null;
    }
}
