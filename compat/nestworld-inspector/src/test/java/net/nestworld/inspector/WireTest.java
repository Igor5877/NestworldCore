package net.nestworld.inspector;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.util.HexFormat;
import net.minecraft.nbt.CompoundTag;
import net.nestworld.inspector.net.Wire;
import org.junit.jupiter.api.Test;

class WireTest {
    /** Same constant as the Core's InspectorTests.GOLDEN_HELLO: both codecs must produce/accept these bytes. */
    static final String GOLDEN_HELLO = "0100000568656c6c6f000000010a000003000870726f746f636f6c0000000100";

    @Test
    void goldenVectorMatchesCore() throws IOException {
        CompoundTag b = new CompoundTag();
        b.putInt("protocol", 1);
        assertEquals(GOLDEN_HELLO, HexFormat.of().formatHex(Wire.encode("hello", 1, b, 1024)));
        Wire.Frame f = Wire.decode(HexFormat.of().parseHex(GOLDEN_HELLO), 4096);
        assertEquals("hello", f.type());
        assertEquals(1, f.schema());
        assertEquals(1, f.body().getInt("protocol"));
    }

    @Test
    void largeBodyIsCompressedAndRoundTrips() throws IOException {
        CompoundTag b = new CompoundTag();
        b.putIntArray("s", new int[20000]);
        byte[] f = Wire.encode("data", 1, b, 1 << 20);
        assertEquals(Wire.FLAG_GZIP, f[1] & Wire.FLAG_GZIP);
        assertEquals(b, Wire.decode(f, Wire.MAX_S2C_NBT).body());
        assertThrows(IOException.class, () -> Wire.decode(f, 1000), "NBT accounting limit must reject");
    }

    @Test
    void malformedFramesAreRejectedNotThrownAsRuntime() throws IOException {
        byte[] good = Wire.encode("data", 1, new CompoundTag(), 1024);
        java.util.Random r = new java.util.Random(7);
        for (int i = 0; i < 2000; i++) {
            byte[] f = java.util.Arrays.copyOf(good, Math.max(0, r.nextInt(good.length + 4)));
            if (f.length > 3 && i % 2 == 0) f[r.nextInt(f.length)] ^= (byte) (1 + r.nextInt(255));
            try {
                Wire.decode(f, Wire.MAX_S2C_NBT);
            } catch (IOException expected) {
                // fine
            }
        }
        byte[] v2 = good.clone();
        v2[0] = 2;
        assertThrows(IOException.class, () -> Wire.decode(v2, Wire.MAX_S2C_NBT));
    }
}
