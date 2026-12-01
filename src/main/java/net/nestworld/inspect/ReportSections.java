package net.nestworld.inspect;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import net.minecraft.nbt.ByteArrayTag;
import net.minecraft.nbt.CollectionTag;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.IntArrayTag;
import net.minecraft.nbt.LongArrayTag;
import net.minecraft.nbt.NumericTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;

/**
 * REPORT-SECTIONS-001: read-only "report.*" sections for player bug reports.
 *
 * <p>{@link #collect} may be called from ANY thread (typically the report I/O thread). The work runs on the server MAIN
 * thread; every registered {@link InspectorSections} section whose id starts with {@code "report."} is evaluated in
 * sorted id order with op level 4 and its NBT result converted to JSON text. Sections must not block: the provider
 * itself is responsible for tryLock/deadline and must return partial data plus {@code "error"} when it cannot read
 * safely. See {@code docs/contracts/ReportSections.md}.
 *
 * <p>The returned future always completes normally (never exceptionally): a watchdog completes it with
 * {@code {"_core": "{\"error\":\"main_thread_timeout\"}"}} if MAIN has not run the task within {@code totalMs + 2000}.
 */
public final class ReportSections {
    private ReportSections() {}

    public static final String PREFIX = "report.";
    public static final int OP_LEVEL = 4;
    public static final int DEFAULT_PER_SECTION_MS = 50;
    public static final int DEFAULT_TOTAL_MS = 150;
    public static final int DEFAULT_MAX_BYTES = 64 * 1024;
    public static final int RADIUS = 32;

    private static final ScheduledExecutorService WATCHDOG = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "NestWorld-ReportSections-Watchdog");
        t.setDaemon(true);
        return t;
    });

    public static CompletableFuture<Map<String, String>> collect(MinecraftServer server, UUID player, int perSectionMs,
            int totalMs, int maxBytes) {
        CompletableFuture<Map<String, String>> result = new CompletableFuture<>();
        try {
            if (server == null) {
                result.complete(core("no_server"));
                return result;
            }
            final long perSectionNs = Math.max(0, perSectionMs) * 1_000_000L;
            final long totalNs = Math.max(0, totalMs) * 1_000_000L;
            Runnable task = () -> {
                if (result.isDone()) return;
                if (Thread.currentThread() != server.getRunningThread()) {
                    // server.execute runs inline on the caller when the server is stopped; never read off MAIN
                    result.complete(core("not_main_thread"));
                    return;
                }
                try {
                    result.complete(runOnMain(server, player, perSectionNs, totalNs, Math.max(0, maxBytes)));
                } catch (Throwable t) {
                    result.complete(core("exception", t));
                }
            };
            if (Thread.currentThread() == server.getRunningThread()) {
                task.run();
                return result;
            }
            if (server.isStopped()) {
                result.complete(core("server_stopped"));
                return result;
            }
            ScheduledFuture<?> wd = WATCHDOG.schedule(() -> { result.complete(core("main_thread_timeout")); },
                    Math.max(0, totalMs) + 2000L, TimeUnit.MILLISECONDS);
            result.whenComplete((m, t) -> wd.cancel(false));
            server.execute(task);
        } catch (Throwable t) {
            result.complete(core("exception", t));
        }
        return result;
    }

    private static Map<String, String> core(String error) {
        return Map.of("_core", "{\"error\":" + quote(error) + "}");
    }

    private static Map<String, String> core(String error, Throwable t) {
        return Map.of("_core", "{\"error\":" + quote(error) + ",\"message\":" + quote(String.valueOf(t)) + "}");
    }

    private static Map<String, String> runOnMain(MinecraftServer server, UUID player, long perSectionNs, long totalNs,
            int maxBytes) {
        long start = System.nanoTime();
        CompoundTag args = new CompoundTag();
        if (player != null) {
            args.putUUID("player", player);
            ServerPlayer sp = server.getPlayerList() == null ? null : server.getPlayerList().getPlayer(player);
            if (sp != null) {
                args.putString("dim", sp.level().dimension().location().toString());
                args.putInt("x", sp.getBlockX());
                args.putInt("y", sp.getBlockY());
                args.putInt("z", sp.getBlockZ());
            }
        }
        args.putInt("radius", RADIUS);

        List<String> ids = new ArrayList<>();
        for (String id : InspectorSections.ids()) if (id.startsWith(PREFIX)) ids.add(id);
        Collections.sort(ids);

        Map<String, String> out = new LinkedHashMap<>();
        for (String id : ids) {
            String key = id.substring(PREFIX.length());
            if (System.nanoTime() - start > totalNs) {
                out.put(key, "{\"error\":\"timeout\"}");
                continue;
            }
            InspectorSections.Section s = InspectorSections.get(id);
            if (s == null) {
                out.put(key, "{\"error\":\"unknown section\"}");
                continue;
            }
            if (OP_LEVEL < s.minOpLevel()) {
                out.put(key, "{\"error\":\"permission\"}");
                continue;
            }
            long t0 = System.nanoTime();
            String json;
            try {
                CompoundTag tag = s.provider().apply(server, args.copy());
                if (tag == null) tag = new CompoundTag();
                long took = System.nanoTime() - t0;
                if (took > perSectionNs) {
                    tag = tag.copy();
                    tag.putLong("slowMs", took / 1_000_000L);
                }
                json = toJson(tag);
            } catch (Throwable t) {
                json = "{\"error\":\"exception\",\"message\":" + quote(String.valueOf(t)) + "}";
            }
            int bytes = json.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > maxBytes) json = "{\"error\":\"too_large\",\"bytes\":" + bytes + "}";
            out.put(key, json);
        }
        return out;
    }

    /** Deterministic NBT to JSON: compound to object (keys sorted: CompoundTag keeps no insertion order), list/arrays to array, numbers as numbers. */
    public static String toJson(Tag tag) {
        StringBuilder sb = new StringBuilder();
        write(sb, tag);
        return sb.toString();
    }

    private static void write(StringBuilder sb, Tag tag) {
        if (tag == null) {
            sb.append("null");
        } else if (tag instanceof CompoundTag c) {
            sb.append('{');
            boolean first = true;
            // CompoundTag is backed by a HashMap (no insertion order in 1.20.1): sorted keys keep the output deterministic
            List<String> keys = new ArrayList<>(c.getAllKeys());
            Collections.sort(keys);
            for (String k : keys) {
                if (!first) sb.append(',');
                first = false;
                sb.append(quote(k)).append(':');
                write(sb, c.get(k));
            }
            sb.append('}');
        } else if (tag instanceof ByteArrayTag b) {
            byte[] a = b.getAsByteArray();
            sb.append('[');
            for (int i = 0; i < a.length; i++) { if (i > 0) sb.append(','); sb.append(a[i]); }
            sb.append(']');
        } else if (tag instanceof IntArrayTag ia) {
            int[] a = ia.getAsIntArray();
            sb.append('[');
            for (int i = 0; i < a.length; i++) { if (i > 0) sb.append(','); sb.append(a[i]); }
            sb.append(']');
        } else if (tag instanceof LongArrayTag la) {
            long[] a = la.getAsLongArray();
            sb.append('[');
            for (int i = 0; i < a.length; i++) { if (i > 0) sb.append(','); sb.append(a[i]); }
            sb.append(']');
        } else if (tag instanceof CollectionTag<?> l) {
            sb.append('[');
            for (int i = 0; i < l.size(); i++) { if (i > 0) sb.append(','); write(sb, l.get(i)); }
            sb.append(']');
        } else if (tag instanceof NumericTag n) {
            Number num = n.getAsNumber();
            if (num instanceof Double d && (d.isNaN() || d.isInfinite())) sb.append(quote(d.toString()));
            else if (num instanceof Float f && (f.isNaN() || f.isInfinite())) sb.append(quote(f.toString()));
            else sb.append(num.toString());
        } else if (tag instanceof StringTag s) {
            sb.append(quote(s.getAsString()));
        } else {
            sb.append(quote(tag.getAsString()));
        }
    }

    static String quote(String s) {
        if (s == null) return "null";
        StringBuilder sb = new StringBuilder(s.length() + 2).append('"');
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            switch (ch) {
                case '"' -> sb.append("\\\"");
                case '\\' -> sb.append("\\\\");
                case '\n' -> sb.append("\\n");
                case '\r' -> sb.append("\\r");
                case '\t' -> sb.append("\\t");
                case '\b' -> sb.append("\\b");
                case '\f' -> sb.append("\\f");
                default -> {
                    if (ch < 0x20) sb.append(String.format("\\u%04x", (int) ch));
                    else sb.append(ch);
                }
            }
        }
        return sb.append('"').toString();
    }
}
