package net.nestworld.inspect;

import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;

/**
 * Registry of inspector data sections. A section is a named, read-only provider of one NBT compound, evaluated on the
 * server MAIN thread on request. Core sections are registered by the Inspector service; compat addons register theirs
 * (reflection-free: this class is public Core API) — no mod-specific code lives in the Core.
 */
public final class InspectorSections {
    private InspectorSections() {}

    /** Minimum op level of any section (viewer level). */
    public static final int OP_VIEW = 2;

    public record Section(String id, int minOpLevel, BiFunction<MinecraftServer, CompoundTag, CompoundTag> provider) {}

    private static final Map<String, Section> SECTIONS = new ConcurrentHashMap<>();

    /** Register or replace a section. {@code provider(server, args)} must be cheap (called on MAIN) and must not mutate game state. */
    public static void register(String id, int minOpLevel, BiFunction<MinecraftServer, CompoundTag, CompoundTag> provider) {
        if (id == null || id.isEmpty() || id.length() > 48) throw new IllegalArgumentException("bad section id");
        SECTIONS.put(id, new Section(id, Math.max(minOpLevel, OP_VIEW), provider));
    }

    public static void unregister(String id) { SECTIONS.remove(id); }

    static Section get(String id) { return id == null ? null : SECTIONS.get(id); }

    public static Set<String> ids() { return Set.copyOf(SECTIONS.keySet()); }

    /** Evaluate a section for a caller with {@code opLevel}; never throws — errors are reported in {@code error}. */
    public static CompoundTag evaluate(MinecraftServer server, String id, CompoundTag args, int opLevel) {
        CompoundTag out;
        Section s = get(id);
        if (s == null) {
            out = new CompoundTag();
            out.putString("error", "unknown section");
        } else if (opLevel < s.minOpLevel()) {
            out = new CompoundTag();
            out.putString("error", "permission");
        } else {
            try {
                out = s.provider().apply(server, args == null ? new CompoundTag() : args);
                if (out == null) out = new CompoundTag();
            } catch (Throwable t) {
                out = new CompoundTag();
                out.putString("error", "section failed: " + t.getClass().getSimpleName());
            }
        }
        return out;
    }
}
