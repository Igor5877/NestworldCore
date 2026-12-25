package net.nestworld.inspector.sdk.commands;

import java.util.Map;

/**
 * The argument part of a node exactly as synced: the parser id (e.g. {@code brigadier:integer}), its serialized
 * properties (bounds, string mode, registry …) and the suggestion provider id when the server announced one.
 *
 * @param parser      parser id; "?" + numeric id when the id could not be resolved to a name
 * @param kind        normalised kind ({@link ArgumentKind#UNKNOWN} for unknown parsers)
 * @param properties  decoded properties (keys: min, max, mode, single, playersOnly, registry, enumClass, multiple …)
 * @param suggestions suggestion provider id (e.g. {@code minecraft:ask_server}), null when none
 */
public record ArgumentSpec(String parser, ArgumentKind kind, Map<String, String> properties, String suggestions) {
    public ArgumentSpec {
        properties = Map.copyOf(properties);
    }

    public String property(String key) { return properties.get(key); }
}
