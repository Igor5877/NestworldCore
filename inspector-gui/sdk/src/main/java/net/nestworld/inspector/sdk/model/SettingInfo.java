package net.nestworld.inspector.sdk.model;

import java.util.List;
import java.util.Map;

/**
 * One server setting (Core settings API, protocol v2 {@code KeyInfo}).
 *
 * @param key          stable key (= core.toml key)
 * @param provider     "core" or an addon provider id
 * @param type         bool, int, long, double, enum, string; protocol v3 adds duration, percentage, memory, list
 * @param min          inclusive bound or null
 * @param enumValues   allowed values (enum only)
 * @param value        effective value now
 * @param defaultValue built-in default ("" when computed)
 * @param pending      value after restart when different, else null
 * @param source       default, jvm, env, file, session, unknown
 * @param modes        modes available to THIS user now (session, persistent)
 * @param live         can change the running server
 * @param restartOnly  takes effect only after a restart
 * @param readOnly     no mode available (see unavailable)
 * @param unavailable  mode → reason code
 * @param revision     per-key revision (for optimistic concurrency)
 * @param impact       (SDK 0.2.0, protocol v3) what changing it does, plain words; "" when unknown
 * @param risks        (0.2.0) known risks
 * @param unit         (0.2.0) base unit of duration (ms|s) / memory (b|kib|mib) keys, else null
 * @param requiredPermission (0.2.0) permission the server needs to change THIS key (CHANGE_SETTINGS, or e.g.
 *                     DEVELOPER_TOOLS); null when the source does not say (protocol v2)
 * @param incompatible (0.2.0) "otherKey=value: reason" texts; the server refuses a batch that would violate them
 */
public record SettingInfo(String key, String provider, String section, String langKey, String description, String note, String type,
                          String min, String max, List<String> enumValues, String value, String defaultValue, String pending,
                          String source, List<String> modes, boolean live, boolean restartOnly, boolean readOnly,
                          Map<String, String> unavailable, long revision, List<String> dependsOn,
                          String impact, List<String> risks, String unit, Permission requiredPermission, List<String> incompatible) {
    public SettingInfo {
        enumValues = List.copyOf(enumValues);
        modes = List.copyOf(modes);
        unavailable = Map.copyOf(unavailable);
        dependsOn = List.copyOf(dependsOn);
        impact = impact == null ? "" : impact;
        risks = risks == null ? List.of() : List.copyOf(risks);
        incompatible = incompatible == null ? List.of() : List.copyOf(incompatible);
    }

    /** SDK 0.1.0 constructor (kept: additive change). */
    public SettingInfo(String key, String provider, String section, String langKey, String description, String note, String type,
                       String min, String max, List<String> enumValues, String value, String defaultValue, String pending,
                       String source, List<String> modes, boolean live, boolean restartOnly, boolean readOnly,
                       Map<String, String> unavailable, long revision, List<String> dependsOn) {
        this(key, provider, section, langKey, description, note, type, min, max, enumValues, value, defaultValue, pending, source, modes, live,
                restartOnly, readOnly, unavailable, revision, dependsOn, "", List.of(), null, null, List.of());
    }
}
