package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.network.Frames;
import net.nestworld.inspector.sdk.network.Nbt;
import org.junit.jupiter.api.Test;

class FramesAndNbtTest {
    /** Same golden vector as the Core's InspectorTests.wireGolden and the client mod's WireTest. */
    @Test
    void goldenVectorMatchesCoreAndClientMod() throws IOException {
        byte[] f = Frames.encode("hello", 1, Map.of("protocol", 1), 8192);
        assertEquals("0100000568656c6c6f000000010a000003000870726f746f636f6c0000000100", HexFormat.of().formatHex(f));
        Frames.Frame d = Frames.decode(f, 1024);
        assertEquals("hello", d.type());
        assertEquals(1, d.body().get("protocol"));
    }

    @Test
    void roundTripAllTypesAndGzip() throws IOException {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("b", (byte) 1); m.put("s", (short) 2); m.put("i", 3); m.put("l", 4L); m.put("f", 5f); m.put("d", 6.0);
        m.put("ba", new byte[] {1, 2}); m.put("str", "ü✓"); m.put("ia", new int[] {7}); m.put("la", new long[] {8L});
        m.put("list", Nbt.NbtList.ofStrings(List.of("a", "b"))); m.put("c", Map.of("x", 1));
        m.put("big", "x".repeat(20_000));   // forces gzip
        byte[] f = Frames.encode("data", 1, m, 1 << 20);
        assertEquals(1, f[1] & 1, "gzip flag");
        Map<String, Object> r = Frames.decode(f, 1 << 20).body();
        assertEquals((byte) 1, r.get("b"));
        assertEquals(4L, r.get("l"));
        assertEquals("ü✓", r.get("str"));
        assertArrayEquals(new int[] {7}, (int[]) r.get("ia"));
        assertEquals(List.of("a", "b"), Nbt.strings(r, "list"));
        assertEquals(1, Nbt.compound(r, "c").get("x"));
    }

    @Test
    void malformedAndOversizedInputIsAnIOExceptionNotACrash() throws IOException {
        assertThrows(IOException.class, () -> Frames.decode(new byte[] {9, 0, 0, 1, 'x', 0, 0, 0, 1}, 1024));
        byte[] ok = Frames.encode("data", 1, Map.of("s", "x".repeat(5000)), 1 << 20);
        assertThrows(IOException.class, () -> Frames.decode(ok, 1000), "accounting limit");
        java.util.Random rnd = new java.util.Random(7);
        for (int i = 0; i < 2000; i++) {
            byte[] junk = ok.clone();
            junk[8 + rnd.nextInt(junk.length - 8)] ^= (byte) (1 + rnd.nextInt(255));
            try {
                Frames.decode(junk, 64 * 1024);
            } catch (IOException expected) {
                // fine
            }
        }
    }

    @Test
    void missingNumberIsNaNNeverZero() {
        assertTrue(Double.isNaN(Nbt.num(Map.of(), "tps")));
    }
}
