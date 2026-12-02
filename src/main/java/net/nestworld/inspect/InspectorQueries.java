package net.nestworld.inspect;

import java.io.DataOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.StringTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * Builders of the on-demand inspector answers (docs/contracts/InspectorProtocol.md "Queries"). Each method states
 * its thread. Every list is capped; nothing here mutates game state.
 */
final class InspectorQueries {
    private InspectorQueries() {}

    static final int MAX_ROWS = 30, MAX_PINS = 500, MAX_DOMAIN_LINES = 80;
    static final long ADDON_SECTION_NS = ReportSections.DEFAULT_PER_SECTION_MS * 1_000_000L,
            ADDON_TOTAL_NS = ReportSections.DEFAULT_TOTAL_MS * 1_000_000L;

    // ------------------------------------------------------------------ Mods (collector thread)

    /** Per-second cumulative snapshots of {@link InspectorMainCost} while it is active (last 15 s). Collector thread. */
    static final class MainCostWindow {
        record Snap(long epochSec, double mainTickMs, Map<String, Long> mod, Map<String, Long> type, Map<String, Long> ent) {}
        private final ArrayDeque<Snap> snaps = new ArrayDeque<>();

        void clear() { snaps.clear(); }

        void add(long epochSec, double mainTickMsThisSecond) {
            snaps.addLast(new Snap(epochSec, mainTickMsThisSecond, toMap(InspectorMainCost.MOD), toMap(InspectorMainCost.TYPE),
                    toMap(InspectorMainCost.ENTITY_MOD)));
            while (snaps.size() > 15) snaps.removeFirst();
        }

        private static Map<String, Long> toMap(Map<String, java.util.concurrent.atomic.LongAdder> m) {
            Map<String, Long> out = new HashMap<>(m.size() * 2);
            for (var e : m.entrySet()) out.put(e.getKey(), e.getValue().sum());
            return out;
        }

        /** {seconds, mainTickMs, deltas...} over the last {@code seconds} (or what exists). */
        CompoundTag window(int seconds) {
            CompoundTag t = new CompoundTag();
            if (snaps.size() < 2) {
                t.putBoolean("warming", true);
                return t;
            }
            Snap newest = snaps.peekLast();
            Snap base = null;
            double mainMs = 0;
            List<Snap> list = new ArrayList<>(snaps);
            for (int k = list.size() - 1; k >= 0; k--) {
                Snap s = list.get(k);
                if (newest.epochSec() - s.epochSec() > seconds) break;
                base = s;
            }
            if (base == null || base == newest) base = list.get(list.size() - 2);
            for (Snap s : list) if (s.epochSec() > base.epochSec() && s.epochSec() <= newest.epochSec()) mainMs += s.mainTickMs();
            t.putInt("seconds", (int) (newest.epochSec() - base.epochSec()));
            t.putFloat("mainTickMs", (float) mainMs);
            t.put("mods", rows(delta(newest.mod(), base.mod()), mainMs));
            t.put("types", rows(delta(newest.type(), base.type()), mainMs));
            t.put("entityMods", rows(delta(newest.ent(), base.ent()), mainMs));
            return t;
        }

        private static Map<String, Long> delta(Map<String, Long> now, Map<String, Long> then) {
            Map<String, Long> d = new HashMap<>();
            for (var e : now.entrySet()) {
                long v = e.getValue() - then.getOrDefault(e.getKey(), 0L);
                if (v > 0) d.put(e.getKey(), v);
            }
            return d;
        }

        private static ListTag rows(Map<String, Long> d, double mainMs) {
            List<Map.Entry<String, Long>> l = new ArrayList<>(d.entrySet());
            l.sort(Map.Entry.<String, Long>comparingByValue().reversed());
            ListTag out = new ListTag();
            for (int i = 0; i < l.size() && i < MAX_ROWS; i++) {
                CompoundTag c = new CompoundTag();
                c.putString("k", l.get(i).getKey());
                double ms = l.get(i).getValue() / 1e6;
                c.putFloat("ms", (float) ms);
                if (mainMs > 0) c.putFloat("share", (float) (ms / mainMs));
                out.add(c);
            }
            return out;
        }
    }

    static CompoundTag mods(InspectorService svc, CompoundTag args) {
        CompoundTag t = new CompoundTag();
        t.putBoolean("mainActive", InspectorMainCost.ACTIVE);
        t.put("main", svc.mainCost.window(Math.max(2, Math.min(14, args.contains("seconds") ? args.getInt("seconds") : 10))));
        for (String kind : new String[] {"blockentity", "entity"}) {
            ListTag l = new ListTag();
            for (var m : net.nestworld.region.TickAttribution.topMods(kind, MAX_ROWS)) {
                CompoundTag c = new CompoundTag();
                c.putString("k", m.modId());
                c.putFloat("ms", (float) m.ms());
                c.putLong("n", m.count());
                l.add(c);
            }
            t.put("all_" + kind, l);
        }
        ListTag chunks = new ListTag();
        for (var c0 : net.nestworld.region.TickAttribution.topChunks(10)) {
            CompoundTag c = new CompoundTag();
            c.putString("dim", c0.dimensionKey());
            c.putInt("cx", c0.chunkX());
            c.putInt("cz", c0.chunkZ());
            c.putFloat("ms", (float) c0.ms());
            chunks.add(c);
        }
        t.put("hotChunks", chunks);
        return t;
    }

    // ------------------------------------------------------------------ Pins (collector thread; concurrent sets)

    static CompoundTag pins() {
        CompoundTag t = new CompoundTag();
        if (!net.nestworld.region.NestworldRegionSystem.isInitialised()) {
            t.putString("error", "region system not initialised");
            return t;
        }
        net.nestworld.region.NestworldPins p = net.nestworld.region.NestworldRegionSystem.get().getPins();
        ListTag mods = new ListTag();
        for (String ns : p.modList()) {
            if (mods.size() >= MAX_PINS) { t.putBoolean("truncated", true); break; }
            CompoundTag c = new CompoundTag();
            c.putString("id", ns);
            c.putString("origin", p.modPinOrigins(ns));
            String sr = p.sessionPinReason(ns);
            if (sr != null) {
                c.putString("session", sr);
                c.putBoolean("inspectorOwned", sr.startsWith(InspectorServer.PIN_REASON_PREFIX));
            }
            reason(c, p.getPinReason("mod", ns));
            mods.add(c);
        }
        t.put("mods", mods);
        ListTag bes = new ListTag();
        for (String id : p.beList()) {
            if (bes.size() >= MAX_PINS) { t.putBoolean("truncated", true); break; }
            CompoundTag c = new CompoundTag();
            c.putString("id", id);
            c.putString("origin", p.bePinOrigins(id));
            reason(c, p.getPinReason("be", id));
            bes.add(c);
        }
        t.put("blockEntities", bes);
        ListTag ents = new ListTag();
        for (String id : p.list()) {
            if (ents.size() >= MAX_PINS) { t.putBoolean("truncated", true); break; }
            CompoundTag c = new CompoundTag();
            c.putString("id", id);
            c.putString("origin", p.entityPinOrigins(id));
            reason(c, p.getPinReason("entity", id));
            ents.add(c);
        }
        t.put("entities", ents);
        t.putInt("positionPins", p.bePositionPinCount());
        ListTag auto = new ListTag();
        for (var r : p.allPinReasons()) {
            if (auto.size() >= 20) break;
            CompoundTag c = new CompoundTag();
            c.putString("kind", r.kind());
            c.putString("key", r.key());
            c.putString("mechanism", r.mechanism());
            c.putInt("count", r.errorCount());
            c.putString("ex", r.exceptionClass());
            c.putLong("time", r.timestampMillis());
            auto.add(c);
        }
        t.put("autoReasons", auto);
        return t;
    }

    private static void reason(CompoundTag c, net.nestworld.region.NestworldPins.PinReason r) {
        if (r == null) return;
        c.putString("auto", r.mechanism() + (r.exceptionClass().isEmpty() ? "" : " " + simple(r.exceptionClass())));
        c.putLong("autoTime", r.timestampMillis());
    }

    private static String simple(String cls) {
        int i = cls.lastIndexOf('.');
        return i < 0 ? cls : cls.substring(i + 1);
    }

    // ------------------------------------------------------------------ Domains (collector thread)

    static CompoundTag domains() {
        CompoundTag t = new CompoundTag();
        ListTag l = new ListTag();
        String s;
        try {
            s = net.nestworld.region.ExecutionDomains.status();
        } catch (Throwable e) {
            s = "unavailable: " + e;
        }
        for (String line : s.split("\n")) {
            if (l.size() >= MAX_DOMAIN_LINES) { t.putBoolean("truncated", true); break; }
            l.add(StringTag.valueOf(line.length() > 300 ? line.substring(0, 300) + "…" : line));
        }
        t.put("lines", l);
        return t;
    }

    // ------------------------------------------------------------------ Addons (MAIN, budgeted)

    /**
     * Every registered {@link InspectorSections} section the caller's op level may see, evaluated on MAIN in sorted id
     * order with the ReportSections budgets: 50 ms per section (longer: kept, "slowMs" added), 150 ms in total (the
     * rest: {"error":"timeout"}, not called), 64 KiB of NBT per section ({"error":"too_large"}).
     */
    static CompoundTag addons(MinecraftServer server, ServerPlayer player, int opLevel) {
        long start = System.nanoTime();
        CompoundTag args = new CompoundTag();
        if (player != null) {
            args.putUUID("player", player.getUUID());
            args.putString("dim", player.level().dimension().location().toString());
            args.putInt("x", player.getBlockX());
            args.putInt("y", player.getBlockY());
            args.putInt("z", player.getBlockZ());
        }
        args.putInt("radius", ReportSections.RADIUS);
        List<String> ids = new ArrayList<>(InspectorSections.ids());
        Collections.sort(ids);
        CompoundTag sections = new CompoundTag();
        int hidden = 0;
        for (String id : ids) {
            InspectorSections.Section s = InspectorSections.get(id);
            if (s == null) continue;
            if (opLevel < s.minOpLevel()) { hidden++; continue; }
            CompoundTag out;
            if (System.nanoTime() - start > ADDON_TOTAL_NS) {
                out = new CompoundTag();
                out.putString("error", "timeout");
            } else {
                long t0 = System.nanoTime();
                try {
                    out = s.provider().apply(server, args.copy());
                    if (out == null) out = new CompoundTag();
                    long took = System.nanoTime() - t0;
                    if (took > ADDON_SECTION_NS) { out = out.copy(); out.putLong("slowMs", took / 1_000_000L); }
                } catch (Throwable e) {
                    out = new CompoundTag();
                    out.putString("error", "exception");
                    out.putString("message", String.valueOf(e));
                }
                int bytes = nbtBytes(out);
                if (bytes > ReportSections.DEFAULT_MAX_BYTES) {
                    out = new CompoundTag();
                    out.putString("error", "too_large");
                    out.putInt("bytes", bytes);
                }
            }
            sections.put(id, out);
        }
        CompoundTag t = new CompoundTag();
        t.put("sections", sections);
        t.putInt("hidden", hidden);
        t.putFloat("tookMs", (System.nanoTime() - start) / 1e6f);
        return t;
    }

    static int nbtBytes(CompoundTag t) {
        int[] n = {0};
        try {
            NbtIo.write(t, new DataOutputStream(new OutputStream() {
                @Override public void write(int b) { n[0]++; }
                @Override public void write(byte[] b, int off, int len) { n[0] += len; }
            }));
        } catch (IOException e) {
            return Integer.MAX_VALUE;
        }
        return n[0];
    }

    static final Comparator<CompoundTag> BY_MS = Comparator.comparingDouble(c -> -c.getFloat("ms"));
}
