package net.nestworld.inspector.sdk.model;

/**
 * One requested change.
 *
 * @param value    new value (canonical string); null for a reset
 * @param revision the key revision the user saw (from {@link SettingInfo#revision()}), -1 = not given
 */
public record SettingChange(String key, String value, long revision) {}
