package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.commands.*;
import org.junit.jupiter.api.Test;

class CommandsTest {
    static void varint(ByteArrayOutputStream o, int n) {
        while ((n & ~0x7f) != 0) { o.write((n & 0x7f) | 0x80); n >>>= 7; }
        o.write(n);
    }

    static void str(ByteArrayOutputStream o, String s) {
        byte[] b = s.getBytes(StandardCharsets.UTF_8);
        varint(o, b.length);
        o.writeBytes(b);
    }

    /** root → nestworld(lit) → status(lit,exec) → <dim>(dimension,exec); tp(lit) redirect→ nestworld; x(lit) → <n>(integer 1..5, exec). */
    static byte[] packet(int parserIdForInteger, int parserIdForDimension) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        varint(o, 7);
        o.write(0); varint(o, 3); varint(o, 1); varint(o, 4); varint(o, 5);                     // 0 root
        o.write(1); varint(o, 1); varint(o, 2); str(o, "nestworld");                              // 1
        o.write(1 | 4); varint(o, 1); varint(o, 3); str(o, "status");                             // 2
        o.write(2 | 4 | 0x10); varint(o, 0); str(o, "dim"); varint(o, parserIdForDimension); str(o, "minecraft:ask_server"); // 3
        o.write(1 | 8); varint(o, 0); varint(o, 1); str(o, "tp");                                 // 4 redirect → 1
        o.write(1); varint(o, 1); varint(o, 6); str(o, "x");                                      // 5
        o.write(2 | 4); varint(o, 0); str(o, "n"); varint(o, parserIdForInteger); o.write(3); o.writeBytes(new byte[] {0, 0, 0, 1, 0, 0, 0, 5}); // 6
        varint(o, 0);
        return o.toByteArray();
    }

    @Test
    void rawPacketParsesBranchesRedirectsTypesAndBounds() throws IOException {
        List<String> ids = ArgumentCatalog.VANILLA_1_20_1;
        CommandTree t = RawCommandsPacketReader.read(packet(ids.indexOf("brigadier:integer"), ids.indexOf("minecraft:dimension")), ids, 1);
        assertEquals(List.of("nestworld", "tp", "x"), t.rootCommands());
        List<CommandPath> paths = CommandPaths.executablePaths(t, null, false);
        assertEquals(List.of("nestworld status", "nestworld status <dim>", "x <n>"), paths.stream().map(CommandPath::syntax).toList());
        assertEquals(2, CommandPaths.executablePaths(t, null, true).stream().filter(CommandPath::viaRedirect).count(), "tp → nestworld paths");
        CommandForm f = CommandForms.describe(t, List.of("x"), null);
        assertEquals("1", f.nextFields().get(0).min());
        assertEquals("5", f.nextFields().get(0).max());
        assertEquals(ArgumentKind.DIMENSION, CommandForms.describe(t, List.of("nestworld", "status"), null).nextFields().get(0).kind());
        assertTrue(CommandForms.describe(t, List.of("nestworld", "status"), null).nextFields().get(0).askServer());
        assertEquals("nestworld status <dim>", CommandCatalog.parse(t, "/tp status minecraft:overworld").canonical(), "redirect followed when parsing");
    }

    @Test
    void forkCyclesStayBoundedWhenFollowingRedirects() {
        // execute → as <t> → (redirect execute) and execute run → (redirect root): a real-server shape that explodes
        // combinatorially unless at most one redirect is followed per path
        CommandTreeBuilder b = new CommandTreeBuilder();
        int ex = b.literal(b.root(), "execute", false);
        int run = b.literal(ex, "run", false);
        b.redirect(run, b.root());
        for (String sub : new String[] {"as", "at", "positioned", "rotated", "facing", "in", "anchored", "align"}) {
            int s = b.literal(ex, sub, false);
            int a = b.argument(s, "t", "minecraft:entity", Map.of(), false, null);
            b.redirect(a, ex);
        }
        for (int i = 0; i < 200; i++) b.literal(b.root(), "c" + i, true);
        CommandTree t = b.build(1, net.nestworld.inspector.sdk.model.Source.CLIENT);
        long t0 = System.nanoTime();
        int n = CommandPaths.executablePaths(t, null, true).size();
        assertTrue(n >= 200 && n < 10_000, "paths " + n);
        assertTrue((System.nanoTime() - t0) / 1_000_000 < 2000);
    }

    @Test
    void unknownParserLayoutIsReportedNotGuessed() {
        List<String> ids = new java.util.ArrayList<>(ArgumentCatalog.VANILLA_1_20_1);
        ids.add("somemod:fancy");
        RawCommandsPacketReader.UnknownParserException e = assertThrows(RawCommandsPacketReader.UnknownParserException.class,
                () -> RawCommandsPacketReader.read(packet(ids.indexOf("somemod:fancy"), 38), ids, 1));
        assertEquals("somemod:fancy", e.parser);
    }

    @Test
    void docsDuplicateIdsRejectedAndArgumentDocsFound() {
        String doc = "{\"schema\":1,\"namespace\":\"x\",\"commands\":[{\"id\":\"x.a\",\"paths\":[\"x <n>\"],\"text\":{\"en_us\":{\"name\":\"A\",\"arguments\":{\"n\":\"1..5\"}}}}]}";
        CommandDocs d = CommandDocs.empty().add(doc);
        assertEquals("1..5", d.argumentDoc("x <n>", "n"));
        assertThrows(IllegalArgumentException.class, () -> CommandDocs.empty().add(doc).add(doc));
        assertEquals(net.nestworld.inspector.sdk.model.RiskClass.UNKNOWN, d.byId("x.a").risk(), "no risk declared → UNKNOWN");
        assertThrows(IllegalArgumentException.class, () -> CommandDocs.empty().add("{\"schema\":2,\"commands\":[]}"));
        assertEquals(Map.of(), Map.of());
    }
}
