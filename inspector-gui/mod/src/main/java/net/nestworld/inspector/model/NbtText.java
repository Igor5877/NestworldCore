package net.nestworld.inspector.model;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CollectionTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;

/** Renders an addon report section (any NBT) as indented "key: value" lines (pure). */
public final class NbtText {
    private NbtText() {}

    public static List<String> lines(CompoundTag t, int maxLines) {
        List<String> out = new ArrayList<>();
        walk(t, "", out, maxLines);
        if (out.size() >= maxLines) out.add("…");
        return out;
    }

    private static void walk(CompoundTag t, String indent, List<String> out, int max) {
        List<String> keys = new ArrayList<>(t.getAllKeys());
        java.util.Collections.sort(keys);
        for (String k : keys) {
            if (out.size() >= max) return;
            Tag v = t.get(k);
            if (v instanceof CompoundTag c) {
                out.add(indent + k + ":");
                walk(c, indent + "  ", out, max);
            } else if (v instanceof CollectionTag<?> l && !l.isEmpty() && l.get(0) instanceof CompoundTag) {
                out.add(indent + k + ": [" + l.size() + "]");
                for (int i = 0; i < l.size() && out.size() < max; i++) {
                    out.add(indent + "  #" + i);
                    walk((CompoundTag) l.get(i), indent + "    ", out, max);
                }
            } else {
                out.add(indent + k + ": " + value(v));
            }
        }
    }

    static String value(Tag v) {
        if (v instanceof StringTag s) return s.getAsString();
        if (v instanceof NumericTag n) return n.getAsNumber().toString();
        if (v instanceof CollectionTag<?> l) {
            StringBuilder sb = new StringBuilder("[");
            for (int i = 0; i < l.size() && i < 12; i++) {
                if (i > 0) sb.append(", ");
                sb.append(value(l.get(i)));
            }
            if (l.size() > 12) sb.append(", … ").append(l.size()).append(" items");
            return sb.append(']').toString();
        }
        return v == null ? "null" : v.getAsString();
    }
}
