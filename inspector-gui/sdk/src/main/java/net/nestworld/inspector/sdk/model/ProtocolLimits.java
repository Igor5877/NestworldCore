package net.nestworld.inspector.sdk.model;

import java.util.Map;

/**
 * Limits the source announced (protocol v3 {@code v3.welcome.limits}; demo: the same numbers). Keys: maxC2S, maxS2C,
 * reqPerSecond, reqBurst, costBurst, costPerSecond, maxInflight, maxStreams, minPeriodMs, outMaxFrames, outMaxBytes,
 * defaultTimeoutMs, maxTimeoutMs, confirmTtlMs, writeBurst, writeEveryMs, maxChanges. Missing key = not announced.
 * Added in SDK 0.2.0.
 */
public record ProtocolLimits(int protocol, Map<String, Long> values) {
    public ProtocolLimits {
        values = Map.copyOf(values);
    }

    public long get(String key, long dflt) { return values.getOrDefault(key, dflt); }
}
