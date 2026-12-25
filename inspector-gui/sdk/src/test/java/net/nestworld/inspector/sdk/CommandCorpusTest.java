package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.commands.*;
import net.nestworld.inspector.sdk.internal.Json;
import net.nestworld.inspector.sdk.knowledge.KnowledgeStore;
import org.junit.jupiter.api.Test;

/**
 * INS-021 over a corpus of REAL synced trees: the commands packets captured on the test rig (Core 47.4.666 + the
 * nwformtest mod) at op 0 and op 4, plus a vanilla 1.20.1 server tree when present. Parsing, forms, counting,
 * redirects / forks, revision rule, local validation.
 */
class CommandCorpusTest {
    static byte[] res(String name) {
        try (InputStream in = CommandCorpusTest.class.getResourceAsStream("/corpus/" + name)) {
            return in == null ? null : in.readAllBytes();
        } catch (java.io.IOException e) {
            throw new AssertionError(e);
        }
    }

    static List<String> parsers(String name) {
        List<String> out = new ArrayList<>();
        for (Object o : Json.arr(Json.parse(new String(res(name), StandardCharsets.UTF_8)))) out.add(String.valueOf(o));
        return out;
    }

    static CommandTree tree(String bin, String parsers) throws Exception {
        return RawCommandsPacketReader.read(res(bin), parsers(parsers), 1);
    }

    @Test
    void realTreesParseAndReport() throws Exception {
        CommandTree op4 = tree("core666-op4.bin", "parsers-core666.json");
        CommandTree op0 = tree("core666-op0.bin", "parsers-core666.json");
        CommandDocs docs = KnowledgeStore.withBuiltIn(null).commandDocs();
        CommandCoverage.Report r4 = CommandCoverage.of(op4, docs), r0 = CommandCoverage.of(op0, docs);
        System.out.println("[corpus] core666 op4:\n" + r4.text() + "[corpus] core666 op0:\n" + r0.text());
        assertEquals(88, r4.roots());
        assertEquals(1271, r4.executablePaths(), "same count as the P0 evidence (redirects not followed)");
        assertTrue(r0.roots() < r4.roots() && r0.executablePaths() < r4.executablePaths());
        assertEquals(r4.executablePaths(), r4.automatic() + r4.textFallback());
        assertTrue(r4.documented() > 0 && r4.documented() < r4.executablePaths());
        assertFalse(op4.rootCommands().contains("nestworld") && !op4.rootCommands().contains("tp"));
        assertFalse(op0.rootCommands().contains("nestworld"), "op 0 does not see /nestworld");
        assertNotEquals(op0.fingerprint(), op4.fingerprint());
    }

    @Test
    void redirectsAliasesAndForksAreExplicitAndBounded() throws Exception {
        CommandTree t = tree("core666-op4.bin", "parsers-core666.json");
        Map<String, String> red = t.redirects();
        assertEquals("teleport", red.get("tp"), "alias");
        assertEquals("nwformtest", red.get("nwft"), "mod alias");
        assertEquals("", red.get("execute run"), "fork to the root");
        assertEquals("execute", red.get("execute as <targets>"), "fork back to execute");
        long t0 = System.nanoTime();
        int followed = CommandPaths.executablePaths(t, "execute", true).size();
        assertTrue(followed > 0 && (System.nanoTime() - t0) / 1_000_000 < 5000, "bounded: " + followed);
        // complex syntax parses through the fork without expanding anything
        CommandCatalog.Parse p = CommandCatalog.parse(t, "/execute as @a[distance=..5, limit=3] at @s run nestworld status minecraft:the_nether full");
        assertTrue(p.complete() && p.executable(), p.error());
        assertEquals("nestworld status <dimension> full", p.canonical());
        CommandCatalog.Parse alias = CommandCatalog.parse(t, "nwft int 5");
        assertTrue(alias.executable());
        assertEquals("nwformtest int <n>", alias.canonical());
        assertFalse(CommandCatalog.parse(t, "nwformtest int 99").complete(), "bounds 1..64 checked locally");
        assertTrue(CommandCatalog.parse(t, "nwformtest").executable(), "executable intermediate node");
    }

    @Test
    void formsCoverEveryStandardTypeOfTheTestMod() throws Exception {
        CommandTree t = tree("core666-op4.bin", "parsers-core666.json");
        Map<String, ArgumentKind> expect = Map.ofEntries(Map.entry("bool", ArgumentKind.BOOLEAN), Map.entry("int", ArgumentKind.INTEGER),
                Map.entry("double", ArgumentKind.DOUBLE), Map.entry("word", ArgumentKind.WORD), Map.entry("phrase", ArgumentKind.QUOTABLE_STRING),
                Map.entry("greedy", ArgumentKind.GREEDY_STRING), Map.entry("player", ArgumentKind.PLAYER), Map.entry("entities", ArgumentKind.ENTITY),
                Map.entry("pos", ArgumentKind.BLOCK_POS), Map.entry("vec", ArgumentKind.VEC3), Map.entry("dim", ArgumentKind.DIMENSION),
                Map.entry("block", ArgumentKind.BLOCK_STATE), Map.entry("item", ArgumentKind.ITEM), Map.entry("id", ArgumentKind.RESOURCE_LOCATION),
                Map.entry("time", ArgumentKind.TIME), Map.entry("color", ArgumentKind.COLOR), Map.entry("uuid", ArgumentKind.UUID),
                Map.entry("nbt", ArgumentKind.NBT_COMPOUND), Map.entry("mode", ArgumentKind.ENUM));
        for (Map.Entry<String, ArgumentKind> e : expect.entrySet()) {
            CommandForm f = CommandForms.describe(t, List.of("nwformtest", e.getKey()), null);
            assertNotNull(f, e.getKey());
            assertEquals(e.getValue(), f.nextFields().get(0).kind(), e.getKey());
            assertEquals(CommandForm.NO_DOCUMENTATION, f.notice());
        }
        assertEquals(ArgumentSyntax.COLORS, CommandForms.describe(t, List.of("nwformtest", "color"), null).nextFields().get(0).choices());
        assertEquals("1", CommandForms.describe(t, List.of("nwformtest", "int"), null).nextFields().get(0).min());
    }

    @Test
    void localValidationOfArgumentForms() {
        assertNull(ArgumentSyntax.check(ArgumentKind.BLOCK_POS, Map.of(), "~ ~-1 ~"));
        assertNull(ArgumentSyntax.check(ArgumentKind.BLOCK_POS, Map.of(), "^ ^ ^2"));
        assertNotNull(ArgumentSyntax.check(ArgumentKind.BLOCK_POS, Map.of(), "^ ~ 1"), "local and world mixed");
        assertNotNull(ArgumentSyntax.check(ArgumentKind.BLOCK_POS, Map.of(), "1.5 2 3"), "block pos needs whole numbers");
        assertNull(ArgumentSyntax.check(ArgumentKind.VEC3, Map.of(), "1.5 -2 .5"));
        assertNotNull(ArgumentSyntax.check(ArgumentKind.VEC2, Map.of(), "^ ^"), "no local coords for vec2");
        assertNull(ArgumentSyntax.check(ArgumentKind.COLUMN_POS, Map.of(), "~10 -4"));
        assertNull(ArgumentSyntax.check(ArgumentKind.ROTATION, Map.of(), "~ 90"));
        assertNull(ArgumentSyntax.check(ArgumentKind.SWIZZLE, Map.of(), "xz"));
        assertNotNull(ArgumentSyntax.check(ArgumentKind.SWIZZLE, Map.of(), "xx"));
        assertNull(ArgumentSyntax.check(ArgumentKind.TIME, Map.of("min", "0"), "5s"));
        assertNotNull(ArgumentSyntax.check(ArgumentKind.TIME, Map.of(), "5h"));
        assertNull(ArgumentSyntax.check(ArgumentKind.COLOR, Map.of(), "dark_red"));
        assertNotNull(ArgumentSyntax.check(ArgumentKind.COLOR, Map.of(), "pink"));
        assertNull(ArgumentSyntax.check(ArgumentKind.UUID, Map.of(), "01234567-89ab-cdef-0123-456789abcdef"));
        assertNull(ArgumentSyntax.check(ArgumentKind.NBT_COMPOUND, Map.of(), "{a:1,b:\"x }\"}"));
        assertNotNull(ArgumentSyntax.check(ArgumentKind.NBT_COMPOUND, Map.of(), "{a:[1,2}"));
        assertNotNull(ArgumentSyntax.check(ArgumentKind.PLAYER, Map.of("single", "true", "playersOnly", "true"), "@e"));
        assertNull(ArgumentSyntax.check(ArgumentKind.PLAYER, Map.of("single", "true", "playersOnly", "true"), "@p"));
        assertNotNull(ArgumentSyntax.check(ArgumentKind.ENTITY, Map.of("single", "true"), "@a"), "only one entity");
        assertNull(ArgumentSyntax.check(ArgumentKind.ENTITY, Map.of("single", "true"), "@a[limit=1]"));
        assertNull(ArgumentSyntax.check(ArgumentKind.DIMENSION, Map.of(), "minecraft:the_nether"));
        assertNull(ArgumentSyntax.check(ArgumentKind.FUNCTION, Map.of(), "#minecraft:tick"));
        assertNull(ArgumentSyntax.check(ArgumentKind.INT_RANGE, Map.of(), "1..5"));
        assertNull(ArgumentSyntax.check(ArgumentKind.DOUBLE, Map.of("min", "-1.5", "max", "2.5"), "2.5"));
        assertNotNull(ArgumentSyntax.check(ArgumentKind.DOUBLE, Map.of("min", "-1.5", "max", "2.5"), "3"));
        assertNull(ArgumentSyntax.check(ArgumentKind.UNKNOWN, Map.of(), "anything goes"), "unknown type = text, server decides");
        // a selector with spaces inside brackets is ONE argument
        assertEquals("@e[type=zombie, limit=1]".length(), ArgumentSyntax.consume(ArgumentKind.ENTITY, "@e[type=zombie, limit=1] rest", 0));
    }

    @Test
    void revisionBumpsOnlyWhenTheSetChangesOrANewSessionBegins() throws Exception {
        CommandTree op4 = tree("core666-op4.bin", "parsers-core666.json");
        CommandTree op0 = tree("core666-op0.bin", "parsers-core666.json");
        CommandTree op4again = tree("core666-op4.bin", "parsers-core666.json");
        TreeRevisions rv = new TreeRevisions();
        TreeRevisions.Accepted a = rv.accept(op4);
        assertTrue(a.changed());
        assertEquals(1, a.tree().revision());
        assertFalse(rv.accept(op4again).changed(), "identical re-sent tree (e.g. /reload without changes): no bump");
        assertEquals(1, rv.revision());
        assertTrue(rv.accept(op0).changed(), "de-op: different visible set");
        assertTrue(rv.accept(op4).changed(), "op again");
        assertEquals(3, rv.revision());
        rv.newSession();
        assertTrue(rv.accept(op4).changed(), "re-login: new revision even for the same tree");
        assertEquals(4, rv.revision());
    }

    @Test
    void vanillaOnlyTreeWhenCaptured() throws Exception {
        if (res("vanilla-op4.bin") == null) return;   // captured on the rig (vanilla 1.20.1 server); see docs
        CommandTree v = tree("vanilla-op4.bin", "parsers-vanilla.json");
        CommandCoverage.Report r = CommandCoverage.of(v, CommandDocs.empty());
        System.out.println("[corpus] vanilla op4:\n" + r.text());
        assertEquals(r.executablePaths(), r.automatic(), "every vanilla argument type is known: no text fallback");
        assertEquals(Map.of("minecraft", r.executablePaths()), r.pathsByOrigin());
        assertEquals("teleport", v.redirects().get("tp"));
    }

    @Test
    void libraryNeverRecordsSecrets() throws Exception {
        CommandTree t = tree("core666-op4.bin", "parsers-core666.json");
        String[] store = {null};
        CommandLibrary lib = new CommandLibrary(new CommandLibrary.Storage() {
            public String load() { return store[0]; }
            public void save(String json) { store[0] = json; }
        });
        CommandDocs docs = CommandDocs.empty().addLenient("{\"schema\":1,\"namespace\":\"nwformtest\",\"commands\":[{\"id\":\"nwformtest.secret\","
                + "\"paths\":[\"nwformtest secret <code>\"],\"secretArguments\":[\"code\"],\"text\":{\"en_us\":{\"name\":\"S\"}}},"
                + "{\"id\":\"nwformtest.int\",\"paths\":[\"nwformtest int <n>\"],\"text\":{\"en_us\":{\"name\":\"I\"}}}]}", "nwformtest");
        assertEquals("login <redacted>", lib.record("/login hunter2 hunter2", t, docs, 1).line());
        assertEquals("nwformtest secret <redacted>", lib.record("nwformtest secret s3cr3t", t, docs, 2).line());
        assertEquals("nwformtest int 5", lib.record("nwformtest int 5", t, docs, 3).line(), "documented, not secret: kept");
        assertEquals("tp <…>", lib.record("tp SomePlayer 0 64 0", t, docs, 4).line(), "undocumented: full input off by default");
        lib.setStoreFullInputOfUnknownCommands(true);
        assertEquals("tp SomePlayer 0 64 0", lib.record("tp SomePlayer 0 64 0", t, docs, 5).line());
        lib.favourite("nestworld status <dimension>", true, 6);
        lib.template("nether", "/execute in minecraft:the_nether run nestworld status", t, docs);
        assertFalse(store[0].contains("hunter2") || store[0].contains("s3cr3t"), store[0]);
        CommandLibrary again = new CommandLibrary(new CommandLibrary.Storage() {
            public String load() { return store[0]; }
            public void save(String json) { store[0] = json; }
        });
        assertEquals(5, again.history().size());
        assertEquals(List.of("nestworld status <dimension>"), again.favourites());
        assertEquals(1, again.templates().size());
    }
}
