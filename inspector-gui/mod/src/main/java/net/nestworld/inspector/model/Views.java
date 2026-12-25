package net.nestworld.inspector.model;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;

/**
 * Typed, read-only views of the Core's payloads (docs/contracts/InspectorProtocol.md "Payloads"). Parsing is lenient:
 * a missing field gets a neutral default (NaN for numbers that may be unknown), unknown fields are ignored — so a newer
 * or older Core never breaks the client. Pure: no Minecraft client classes, unit-tested.
 */
public final class Views {
    private Views() {}

    static float f(CompoundTag t, String k) { return t.contains(k, Tag.TAG_ANY_NUMERIC) ? t.getFloat(k) : Float.NaN; }

    static List<CompoundTag> list(CompoundTag t, String k) {
        List<CompoundTag> out = new ArrayList<>();
        ListTag l = t.getList(k, Tag.TAG_COMPOUND);
        for (int i = 0; i < l.size(); i++) out.add(l.getCompound(i));
        return out;
    }

    // ------------------------------------------------------------------ overview

    public record Kpi(float tickMs, float serialMs, float waitMs, float parallelMs, float fraction) {}
    /** Optional v1 fields. No estimate from the client's own JVM or from RSS minus heap. */
    public record Heap(int usedMb, int committedMb, int maxMb, int afterGcMb, long gcCount, long oldGcCount,
                       long gcPauseMsTotal, boolean afterGcHeapOnly, long afterGcAgeMs, int nonHeapUsedMb,
                       int rssMb, int containerUsedMb, int containerLimitMb, int containerInactiveFileMb,
                       int legacyPoolSumMb) {
        static Heap of(CompoundTag h) {
            boolean fixed = h.contains("afterGcHeapOnly", Tag.TAG_BYTE) && h.getByte("afterGcHeapOnly") == 1;
            int after = size(h, "afterGcMb");
            int limit = size(h, "containerLimitMb");
            int max = size(h, "maxMb");
            return new Heap(size(h, "usedMb"), size(h, "committedMb"), max > 0 ? max : -1,
                    fixed ? after : -1, counter(h, "gcCount"), counter(h, "oldGcCount"), counter(h, "gcPauseMsTotal"),
                    fixed, fixed && after >= 0 ? counter(h, "afterGcAgeMs") : -1, size(h, "nonHeapUsedMb"),
                    size(h, "rssMb"), size(h, "containerUsedMb"), limit > 0 ? limit : -1,
                    size(h, "containerInactiveFileMb"), fixed ? -1 : after);
        }

        private static long counter(CompoundTag h, String key) {
            if (!h.contains(key, Tag.TAG_ANY_NUMERIC) || !Double.isFinite(h.getDouble(key))) return -1;
            return Math.max(-1, h.getLong(key));
        }

        private static int size(CompoundTag h, String key) {
            long n = counter(h, key);
            return n > Integer.MAX_VALUE ? -1 : (int) n;
        }

        public float fraction() {
            return usedMb >= 0 && maxMb > 0 ? (float) usedMb / maxMb : Float.NaN;
        }

        /** The Core subtracts bytes before rounding to MiB. Display only an estimate from the two rounded fields. */
        public int workingSetEstimateMb() {
            if (containerUsedMb < 0 || containerInactiveFileMb < 0 || containerInactiveFileMb > containerUsedMb)
                return -1;
            return containerUsedMb - containerInactiveFileMb;
        }
    }
    public record Player(String name, String dim, int x, int y, int z, int region) {}
    public record Dim(String id, float ms, int players, int chunks, boolean managed, int regions, int freeRunning,
                      Map<String, Float> phases) {}
    public record Alert(String id, String key, List<String> args, String text, long since, boolean event) {
        public boolean legacyGrowth() { return "heapGrowth".equals(key); }
        static Alert of(CompoundTag c) {
            List<String> a = new ArrayList<>();
            ListTag l = c.getList("args", Tag.TAG_STRING);
            for (int i = 0; i < l.size(); i++) a.add(l.getString(i));
            return new Alert(c.getString("id"), c.getString("key"), a, c.getString("text"), c.getLong("since"), c.getBoolean("event"));
        }
    }
    public record Overview(long time, float tps, float mspt, float msptMax, Kpi kpi, Heap heap, List<Player> players,
                           List<Dim> dims, List<Alert> alerts, int longTicks10m, String core, long uptimeS) {}

    public static Overview overview(CompoundTag t) {
        Kpi kpi = null;
        if (t.contains("kpi", Tag.TAG_COMPOUND)) {
            CompoundTag k = t.getCompound("kpi");
            kpi = new Kpi(f(k, "tickMs"), f(k, "serialMs"), f(k, "waitMs"), f(k, "parallelMs"), f(k, "fraction"));
        }
        CompoundTag h = t.getCompound("heap");
        Heap heap = Heap.of(h);
        List<Player> players = new ArrayList<>();
        for (CompoundTag p : list(t, "players")) {
            int[] pos = p.getIntArray("pos");
            players.add(new Player(p.getString("name"), p.getString("dim"), pos.length > 0 ? pos[0] : 0, pos.length > 1 ? pos[1] : 0,
                    pos.length > 2 ? pos[2] : 0, p.contains("region") ? p.getInt("region") : Integer.MIN_VALUE));
        }
        List<Dim> dims = new ArrayList<>();
        for (CompoundTag d : list(t, "dims")) {
            Map<String, Float> ph = new LinkedHashMap<>();
            CompoundTag pc = d.getCompound("phases");
            for (String k : pc.getAllKeys()) ph.put(k, pc.getFloat(k));
            dims.add(new Dim(d.getString("id"), f(d, "ms"), d.getInt("players"), d.getInt("chunks"), d.getBoolean("managed"),
                    d.getInt("regions"), d.getInt("freeRunning"), ph));
        }
        List<Alert> alerts = new ArrayList<>();
        for (CompoundTag a : list(t, "alerts")) alerts.add(Alert.of(a));
        return new Overview(t.getLong("t"), f(t, "tps"), f(t, "mspt"), f(t, "msptMax"), kpi, heap, players, dims, alerts,
                t.getInt("longTicks10m"), t.getString("core"), t.getLong("uptimeS"));
    }

    // ------------------------------------------------------------------ regions

    public record Region(int id, int minCX, int minCZ, int maxCX, int maxCZ, float ms, boolean freeRunning, int entities) {
        public long chunks() { return (long) (maxCX - minCX + 1) * (maxCZ - minCZ + 1); }
        public boolean contains(int cx, int cz) { return cx >= minCX && cx <= maxCX && cz >= minCZ && cz <= maxCZ; }
    }
    public record DimRegions(String id, int band, List<Region> regions) {
        public Region at(int cx, int cz) {
            for (Region r : regions) if (r.contains(cx, cz)) return r;
            return null;
        }
    }

    public static List<DimRegions> regions(CompoundTag t) {
        List<DimRegions> out = new ArrayList<>();
        for (CompoundTag d : list(t, "dims")) {
            List<Region> rs = new ArrayList<>();
            for (CompoundTag r : list(d, "regions")) {
                int[] b = r.getIntArray("b");
                if (b.length < 4) continue;
                rs.add(new Region(r.getInt("id"), b[0], b[1], b[2], b[3], f(r, "ms"), r.getBoolean("fr"), r.getInt("ents")));
            }
            out.add(new DimRegions(d.getString("id"), d.getInt("band"), rs));
        }
        return out;
    }

    // ------------------------------------------------------------------ history

    public record History(int tier, int stepSeconds, long endEpoch, Map<String, float[]> series) {
        public float[] get(String name) {
            float[] v = series.get(name);
            return v == null ? new float[0] : v;
        }
    }

    public static History history(CompoundTag t) {
        Map<String, float[]> m = new LinkedHashMap<>();
        CompoundTag s = t.getCompound("s");
        for (String k : s.getAllKeys()) {
            int[] c = s.getIntArray(k);
            float[] v = new float[c.length];
            for (int i = 0; i < c.length; i++) v[i] = c[i] == Integer.MIN_VALUE ? Float.NaN : c[i] / 100f;
            m.put(k, v);
        }
        return new History(t.getInt("tier"), Math.max(1, t.getInt("step")), t.getLong("end"), m);
    }

    // ------------------------------------------------------------------ mods

    public record Row(String key, float ms, float share, long count) {}
    public record Hot(String dim, int cx, int cz, float ms) {}
    public record Mods(boolean mainActive, boolean warming, int seconds, float mainTickMs, List<Row> mainMods, List<Row> mainTypes,
                       List<Row> mainEntityMods, List<Row> allBlockEntity, List<Row> allEntity, List<Hot> hot) {}

    static List<Row> rows(CompoundTag t, String k) {
        List<Row> out = new ArrayList<>();
        for (CompoundTag c : list(t, k)) out.add(new Row(c.getString("k"), f(c, "ms"), f(c, "share"), c.getLong("n")));
        return out;
    }

    public static Mods mods(CompoundTag t) {
        CompoundTag m = t.getCompound("main");
        List<Hot> hot = new ArrayList<>();
        for (CompoundTag c : list(t, "hotChunks")) hot.add(new Hot(c.getString("dim"), c.getInt("cx"), c.getInt("cz"), f(c, "ms")));
        return new Mods(t.getBoolean("mainActive"), m.getBoolean("warming"), m.getInt("seconds"), f(m, "mainTickMs"),
                rows(m, "mods"), rows(m, "types"), rows(m, "entityMods"), rows(t, "all_blockentity"), rows(t, "all_entity"), hot);
    }

    // ------------------------------------------------------------------ pins

    public record Pin(String id, String origin, String session, boolean inspectorOwned, String auto) {}
    public record Pins(List<Pin> mods, List<Pin> blockEntities, List<Pin> entities, int positionPins, boolean truncated,
                       String error) {}

    static List<Pin> pinRows(CompoundTag t, String k) {
        List<Pin> out = new ArrayList<>();
        for (CompoundTag c : list(t, k)) {
            out.add(new Pin(c.getString("id"), c.getString("origin"), c.getString("session"), c.getBoolean("inspectorOwned"),
                    c.getString("auto")));
        }
        return out;
    }

    public static Pins pins(CompoundTag t) {
        return new Pins(pinRows(t, "mods"), pinRows(t, "blockEntities"), pinRows(t, "entities"), t.getInt("positionPins"),
                t.getBoolean("truncated"), t.getString("error"));
    }

    // ------------------------------------------------------------------ why it dropped

    public record LongTick(long time, int tick, float ms, String gc, long gcMs, String dim, float dimMs, String phase, float phaseMs,
                           String top, String topMs) {}
    public record Spikes(List<LongTick> ticks, int thresholdMs) {}

    public static Spikes spikes(CompoundTag t) {
        List<LongTick> out = new ArrayList<>();
        for (CompoundTag c : list(t, "ticks")) {
            out.add(new LongTick(c.getLong("t"), c.getInt("tick"), f(c, "ms"), c.getString("gc"), c.getLong("gcMs"),
                    c.getString("dim"), f(c, "dimMs"), c.getString("phase"), f(c, "phaseMs"), c.getString("top"), c.getString("topMs")));
        }
        return new Spikes(out, t.getInt("thresholdMs"));
    }

    // ------------------------------------------------------------------ near (overlay)

    public static final int NONE = Integer.MIN_VALUE;
    public record Be(long pos, String type, int domain, byte reason, int group) {}
    public record Near(String dim, int cx, int cz, int r, boolean managed, int band, int[] chunks, byte[] flags, List<Be> bes,
                       boolean truncated) {
        public int chunkRegion(int x, int z) {
            int dx = x - cx, dz = z - cz;
            if (Math.abs(dx) > r || Math.abs(dz) > r) return NONE;
            int i = (dx + r) * (2 * r + 1) + (dz + r);
            return i < chunks.length ? chunks[i] : NONE;
        }
        public byte chunkFlags(int x, int z) {
            int dx = x - cx, dz = z - cz;
            if (Math.abs(dx) > r || Math.abs(dz) > r) return 0;
            int i = (dx + r) * (2 * r + 1) + (dz + r);
            return i < flags.length ? flags[i] : 0;
        }
    }

    public static Near near(CompoundTag t) {
        ListTag tl = t.getList("types", Tag.TAG_STRING);
        String[] types = new String[tl.size()];
        for (int i = 0; i < types.length; i++) types[i] = tl.getString(i);
        long[] pos = t.getLongArray("be");
        int[] bt = t.getIntArray("bt"), bd = t.getIntArray("bd"), bg = t.getIntArray("bg");
        byte[] br = t.getByteArray("br");
        List<Be> bes = new ArrayList<>(pos.length);
        for (int i = 0; i < pos.length && i < bt.length && i < bd.length && i < br.length && i < bg.length; i++) {
            bes.add(new Be(pos[i], bt[i] >= 0 && bt[i] < types.length ? types[bt[i]] : "?", bd[i], br[i], bg[i]));
        }
        return new Near(t.getString("dim"), t.getInt("cx"), t.getInt("cz"), t.getInt("r"), t.getBoolean("managed"), t.getInt("band"),
                t.getIntArray("chunks"), t.getByteArray("flags"), bes, t.getBoolean("truncated"));
    }

    /** Translation key suffix of a near-view reason code (same numbering as the Core). */
    public static String reasonKey(byte r) {
        return switch (r) {
            case 0 -> "interior";
            case 1 -> "band";
            case 2 -> "no_region";
            case 3 -> "type_pin";
            case 4 -> "mod_pin";
            case 5 -> "position_pin";
            case 6 -> "cascade_safe";
            case 7 -> "unexplained";
            case 8 -> "unmanaged";
            case 9 -> "error";
            default -> "unknown";
        };
    }
}
