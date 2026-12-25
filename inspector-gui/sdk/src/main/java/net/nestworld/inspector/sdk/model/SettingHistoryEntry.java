package net.nestworld.inspector.sdk.model;

/** One applied settings change (INS-011 history, section {@code core.settings.history}). Added in SDK 0.2.0. */
public record SettingHistoryEntry(long timeMillis, String actor, String key, String oldValue, String newValue, String scope, String operation,
                                  String requestId) {}
