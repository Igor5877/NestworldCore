package net.nestworld.compat.cucumber.core;

import static net.nestworld.compat.cucumber.core.Fixtures.*;
import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** §4 row 3: the choice rules of Cucumber 7.0.16, compared with a verbatim copy of the original comparator. */
class OriginalBehaviourTest {
    /** Verbatim from the decompiled TagMapper.addTagToFile (lines 154–160), with String items. */
    static String original(List<String> members, List<String> mods) {
        return members.stream().min((item1, item2) -> {
            String id1 = item1.equals(AIR) ? null : item1;
            int index1 = id1 != null ? mods.indexOf(id1.substring(0, id1.indexOf(':'))) : -1;
            String id2 = item2.equals(AIR) ? null : item2;
            int index2 = id2 != null ? mods.indexOf(id2.substring(0, id2.indexOf(':'))) : -1;
            return index1 > index2 ? 1 : (index1 == -1 ? 0 : -1);
        }).orElse(AIR);
    }

    @Test
    void selectorEqualsOriginalOnRandomTags() {
        Random r = new Random(20261220);
        String[] ns = {"thermal", "mekanism", "ftbmaterials", "ae2", "tconstruct", "unknownmod", "appliedenergistics2", "alltheores"};
        for (int c = 0; c < 20000; c++) {
            List<String> mods = new ArrayList<>();
            int pm = r.nextInt(6);
            for (int i = 0; i < pm; i++) mods.add(ns[r.nextInt(ns.length)]);
            List<String> members = new ArrayList<>();
            int n = r.nextInt(7);
            for (int i = 0; i < n; i++) members.add(ns[r.nextInt(ns.length)] + ":item" + r.nextInt(3));
            String got = TagSelector.pick(members, i -> i.substring(0, i.indexOf(':')), mods, AIR);
            assertEquals(original(members, mods), got, "case " + c + " members=" + members + " mods=" + mods);
        }
    }

    Generation<String> gen(Env env, String cfgJson, Map<String, List<String>> tags) throws Exception {
        return new Generation<>(1, TagConfig.parse(cfgJson.getBytes()), tags(tags), env);
    }

    @Test
    void explicitMappingWinsOverTagAndIsNotRewritten() throws Exception {
        Env env = new Env();
        env.items.add("mod:manual");
        var g = gen(env, "{\"forge:x\": \"mod:manual\"}", Map.of("forge:x", List.of("thermal:x")));
        assertEquals("mod:manual", g.resolve("forge:x").item());
        assertEquals("CONFIG", g.resolve("forge:x").source());
        assertTrue(g.decisions.isEmpty());
    }

    @Test
    void almostUnifiedWinsAndIsNeverWritten() throws Exception {
        Env env = new Env();
        env.items.add("mod:manual");
        env.au.put("forge:x", "ftbmaterials:x");
        var g = gen(env, "{\"forge:x\": \"mod:manual\", \"forge:y\": \"null\"}", Map.of("forge:x", List.of("thermal:x")));
        env.au.put("forge:y", "ftbmaterials:y");
        assertEquals("ftbmaterials:x", g.resolve("forge:x").item());
        assertEquals("ftbmaterials:y", g.resolve("forge:y").item());
        assertTrue(g.decisions.isEmpty(), "AU result never written over a manual choice nor into an unset entry");
    }

    @Test
    void oneAndManyMembersUsePriorities() throws Exception {
        Env env = new Env();
        var g = gen(env, "{}", Map.of("forge:one", List.of("ftbmaterials:one"),
                "forge:many", List.of("ftbmaterials:m", "mekanism:m", "thermal:m"),
                "forge:prio", List.of("mekanism:p", "thermal:p"),
                "forge:noprio", List.of("zzz:m", "aaa:m")));
        assertEquals("ftbmaterials:one", g.resolve("forge:one").item());
        // Cucumber's comparator returns 0 when the left item is unprioritised, so an unprioritised FIRST member wins:
        assertEquals("ftbmaterials:m", g.resolve("forge:many").item());
        assertEquals("thermal:p", g.resolve("forge:prio").item());
        assertEquals("zzz:m", g.resolve("forge:noprio").item(), "not alphabetical: first in tag order");
        assertEquals("ftbmaterials:m", g.decisions.get("forge:many").value());
    }

    @Test
    void nullStringEmptyStringJsonNullAndEmptyTag() throws Exception {
        Env env = new Env();
        var g = gen(env, "{\"forge:a\": \"null\", \"forge:b\": \"\", \"forge:c\": null, \"forge:empty\": \"null\"}",
                Map.of("forge:a", List.of("thermal:a"), "forge:b", List.of("thermal:b"), "forge:c", List.of("thermal:c"),
                        "forge:empty", List.of()));
        assertEquals("thermal:a", g.resolve("forge:a").item());
        assertEquals("thermal:b", g.resolve("forge:b").item());
        assertEquals("thermal:c", g.resolve("forge:c").item());
        assertEquals(AIR, g.resolve("forge:empty").item());
        assertEquals("EMPTY", g.resolve("forge:empty").source());
        assertEquals("thermal:a", g.decisions.get("forge:a").value());
        assertEquals("thermal:b", g.decisions.get("forge:b").value());
        assertNull(g.decisions.get("forge:c"), "JSON null is never overwritten");
        assertEquals("null", g.decisions.get("forge:empty").value(), "no invented item for an empty tag");
        TagConfig after = g.config.with(Map.copyOf(g.decisions));
        assertEquals(TagConfig.Kind.JSON_NULL, after.kind("forge:c"));
        assertTrue(after.sameAs(after.with(Map.of("forge:empty", TagConfig.Decision.fill("null")))), "no semantic change → no write");
    }

    @Test
    void missingModWithAndWithoutAutoRefresh() throws Exception {
        Env env = new Env();
        var g = gen(env, "{\"forge:x\": \"gone:item\"}", Map.of("forge:x", List.of("thermal:x")));
        assertEquals("thermal:x", g.resolve("forge:x").item());
        assertEquals(new TagConfig.Decision("thermal:x", "gone:item"), g.decisions.get("forge:x"));
        env.autoRefresh = false;
        var g2 = gen(env, "{\"forge:x\": \"gone:item\"}", Map.of("forge:x", List.of("thermal:x")));
        assertEquals(AIR, g2.resolve("forge:x").item());
        assertTrue(g2.decisions.isEmpty());
    }

    @Test
    void unknownTagIsRecordedOnce() throws Exception {
        Env env = new Env();
        var g = gen(env, "{}", Map.of("forge:new", List.of("thermal:n")));
        g.resolve("forge:new");
        g.resolve("forge:new");
        assertEquals(1, g.unknownTags.size());
        assertEquals(1, g.decisions.size());
        assertEquals(1, g.cacheHits.get());
    }

    @Test
    void strictParserRejectsWhatCucumberWouldMisread() {
        for (String bad : new String[]{"{\"a:b\": \"null\"}}", "{\"a:b\": \"x:y\", \"a:b\": \"z:w\"}", "[1]", "{\"a:b\": \"null\"", "", "{\"a\":1}x"})
            assertThrows(TagConfig.ParseException.class, () -> TagConfig.parse(bad.getBytes()), bad);
        assertThrows(TagConfig.ParseException.class, () -> TagConfig.parse(new byte[]{'{', '"', (byte) 0xC3, '"', ':', '1', '}'}));
    }
}
