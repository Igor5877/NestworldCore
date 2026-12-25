package net.nestworld.inspector.net;

import java.io.DataInput;
import java.io.IOException;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.ByteTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.DoubleTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.IntTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.LongTag;
import net.minecraft.nbt.ShortTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/**
 * Client copy of the Core's strict reader (net.nestworld.inspect.InspectorNbt). Strict NBT reader for inspector frames. Same wire format as {@code NbtIo.write} (named root compound,
 * big-endian), but a malformed input is a plain {@link IOException}: vanilla's {@code NbtIo.read} turns any
 * IOException inside a compound into a {@code ReportedException} with a full {@code CrashReport}, whose
 * {@code SystemReport} runs {@code lshw} — seconds per malformed frame (found by the in-server self-test: 2000 fuzzed
 * frames held the Server thread for minutes). Limits: nesting depth 32, accounted bytes ≤ the caller's limit, array
 * and list lengths checked before allocation.
 */
public final class SafeNbt {
    private SafeNbt() {}

    static final int MAX_DEPTH = 32;

    public static CompoundTag read(DataInput in, long limit) throws IOException {
        long[] used = {0};
        byte type = in.readByte();
        if (type != Tag.TAG_COMPOUND) throw new IOException("root is not a compound: " + type);
        in.readUTF();   // root name
        return compound(in, 0, used, limit);
    }

    private static void account(long[] used, long n, long limit) throws IOException {
        if (n < 0 || (used[0] += n) > limit) throw new IOException("NBT larger than " + limit + " bytes");
    }

    private static CompoundTag compound(DataInput in, int depth, long[] used, long limit) throws IOException {
        if (depth > MAX_DEPTH) throw new IOException("NBT nested too deep");
        CompoundTag c = new CompoundTag();
        account(used, 48, limit);
        for (byte t; (t = in.readByte()) != Tag.TAG_END; ) {
            String key = in.readUTF();
            account(used, 28 + 2L * key.length(), limit);
            c.put(key, payload(t, in, depth + 1, used, limit));
        }
        return c;
    }

    private static Tag payload(byte t, DataInput in, int depth, long[] used, long limit) throws IOException {
        switch (t) {
            case Tag.TAG_BYTE -> { account(used, 9, limit); return ByteTag.valueOf(in.readByte()); }
            case Tag.TAG_SHORT -> { account(used, 10, limit); return ShortTag.valueOf(in.readShort()); }
            case Tag.TAG_INT -> { account(used, 12, limit); return IntTag.valueOf(in.readInt()); }
            case Tag.TAG_LONG -> { account(used, 16, limit); return LongTag.valueOf(in.readLong()); }
            case Tag.TAG_FLOAT -> { account(used, 12, limit); return FloatTag.valueOf(in.readFloat()); }
            case Tag.TAG_DOUBLE -> { account(used, 16, limit); return DoubleTag.valueOf(in.readDouble()); }
            case Tag.TAG_STRING -> {
                String s = in.readUTF();
                account(used, 36 + 2L * s.length(), limit);
                return StringTag.valueOf(s);
            }
            case Tag.TAG_BYTE_ARRAY -> {
                int n = in.readInt();
                account(used, 24 + (long) n, limit);
                byte[] b = new byte[n];
                in.readFully(b);
                return new ByteArrayTag(b);
            }
            case Tag.TAG_INT_ARRAY -> {
                int n = in.readInt();
                account(used, 24 + 4L * n, limit);
                int[] a = new int[n];
                for (int i = 0; i < n; i++) a[i] = in.readInt();
                return new IntArrayTag(a);
            }
            case Tag.TAG_LONG_ARRAY -> {
                int n = in.readInt();
                account(used, 24 + 8L * n, limit);
                long[] a = new long[n];
                for (int i = 0; i < n; i++) a[i] = in.readLong();
                return new LongArrayTag(a);
            }
            case Tag.TAG_LIST -> {
                if (depth > MAX_DEPTH) throw new IOException("NBT nested too deep");
                byte et = in.readByte();
                int n = in.readInt();
                account(used, 37 + 4L * Math.max(0, n), limit);
                if (n < 0 || (et == Tag.TAG_END && n > 0)) throw new IOException("bad list");
                ListTag l = new ListTag();
                for (int i = 0; i < n; i++) {
                    if (!l.add(payload(et, in, depth + 1, used, limit))) throw new IOException("mixed list");
                }
                return l;
            }
            case Tag.TAG_COMPOUND -> { return compound(in, depth, used, limit); }
            default -> throw new IOException("bad tag type " + t);
        }
    }
}
