package net.nestworld.compat.cucumber.core;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import net.nestworld.compat.cucumber.gate.Gate;

/** Shared fixtures. Items are plain strings ("ns:path"); "minecraft:air" is air. */
final class Fixtures {
    private Fixtures() {}

    /** The owner's valid Git cucumber-tags.json, reconstructed byte-exactly (181 bytes, sha256 f7b5eb07…). */
    static final String VALID_181 = "{\n  \"__comment\": \"Instructions: https://blakesmods.com/docs/cucumber/tags-config\",\n"
            + "  \"forge:gems/peridot\": \"null\",\n  \"forge:ingots/mithril\": \"null\",\n  \"forge:ingots/brass\": \"null\"\n}";
    static final String VALID_SHA = "f7b5eb07607274dbd0db7c3f19e5f1e1ebe1acdc6d76dd22e1cd1782591ef08a";
    static final String CORRUPT_SHA = "944cc575b1c04c1381cbc84667c75d6c225c6803f9726eaae3abbc1d040caa3e";
    static final String AIR = "minecraft:air";

    static String sha(byte[] b) { return Gate.sha256(b); }
    static String sha(Path p) throws Exception { return sha(Files.readAllBytes(p)); }

    static Path write(Path p, String s) throws Exception {
        Files.writeString(p, s, StandardCharsets.UTF_8);
        return p;
    }

    /** Cucumber's own JSON object + added "null" properties, serialized with the same Gson settings. */
    static String cucumberJson(String base, String... addNullKeys) {
        JsonObject o = JsonParser.parseString(base).getAsJsonObject();
        for (String k : addNullKeys) o.addProperty(k, "null");
        return TagConfig.GSON.toJson(o);
    }

    static final class Env implements Generation.Env<String> {
        final Map<String, String> au = new HashMap<>();
        final java.util.Set<String> items = new java.util.HashSet<>();
        List<String> prio = List.of("thermal", "mekanism", "tconstruct", "immersiveengineering", "appliedenergistics2");
        boolean autoRefresh = true;
        @Override public String almostUnified(String tag) { return au.get(tag); }
        @Override public String item(String id) { return items.contains(id) ? id : null; }
        @Override public String id(String item) { return item == null || item.equals(AIR) ? null : item; }
        @Override public List<String> modPriorities() { return prio; }
        @Override public boolean autoRefresh() { return autoRefresh; }
        @Override public String air() { return AIR; }
    }

    static Supplier<Map<String, List<String>>> tags(Map<String, List<String>> m) { return () -> m; }
}
