package net.nestworld.compat.cucumber.testkit;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/** Counters for Cucumber's original writers. No Minecraft references (called from early mixin code). */
public final class WriterTrace {
    private WriterTrace() {}
    static final Logger LOG = LogManager.getLogger("nwcuprobe");
    public static final AtomicInteger active = new AtomicInteger(), maxActive = new AtomicInteger();
    public static final AtomicLong saves = new AtomicLong(), generates = new AtomicLong(), overlaps = new AtomicLong(),
            reloadTagMappings = new AtomicLong(), addTagSave = new AtomicLong(), addTagNoSave = new AtomicLong();
    public static final Map<String, AtomicLong> savesByThreadKind = new ConcurrentHashMap<>();
    public static final Map<String, String> activeThreads = new ConcurrentHashMap<>();

    public static String kind(String n) {
        if (n.startsWith("KubeJS")) return "kubejs";
        if (n.startsWith("Netty")) return "netty";
        if (n.equals("Server thread") || n.equals("main")) return "server/main";
        return "other";
    }

    public static void enter(String what) {
        String t = Thread.currentThread().getName();
        int n = active.incrementAndGet();
        maxActive.accumulateAndGet(n, Math::max);
        activeThreads.put(t + "#" + Thread.currentThread().getId(), what);
        (what.equals("saveToFile") ? saves : generates).incrementAndGet();
        savesByThreadKind.computeIfAbsent(kind(t), k -> new AtomicLong()).incrementAndGet();
        if (n > 1) {
            overlaps.incrementAndGet();
            LOG.warn("NWCUPROBE WRITER-OVERLAP n={} {} thread={} active={}", n, what, t, activeThreads);
        }
        LOG.info("NWCUPROBE WRITER-ENTER {} thread={} active={} t={}", what, t, n, System.nanoTime());
    }

    static final long DELAY_MS = Long.getLong("nwcuprobe.writeDelayMs", 0L);

    public static void forcedDelay() {
        if (DELAY_MS <= 0) return;
        try {
            Thread.sleep(DELAY_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    public static void exit(String what) {
        String t = Thread.currentThread().getName();
        activeThreads.remove(t + "#" + Thread.currentThread().getId());
        int n = active.decrementAndGet();
        LOG.info("NWCUPROBE WRITER-EXIT {} thread={} active={} t={}", what, t, n, System.nanoTime());
    }

    public static void event(String what) {
        if (what.equals("reloadTagMappings")) reloadTagMappings.incrementAndGet();
        LOG.info("NWCUPROBE EVENT {} thread={}", what, Thread.currentThread().getName());
    }

    public static void addTag(String tag, boolean save) {
        (save ? addTagSave : addTagNoSave).incrementAndGet();
        LOG.info("NWCUPROBE ADDTAG tag={} save={} thread={}", tag, save, Thread.currentThread().getName());
    }

    public static String summary() {
        return "forcedDelayMs=" + DELAY_MS + " origSaves=" + saves + " origGenerates=" + generates + " maxConcurrentOrigWriters=" + maxActive + " overlaps=" + overlaps
                + " savesByThread=" + savesByThreadKind + " origReloadTagMappings=" + reloadTagMappings + " addTagSave=" + addTagSave
                + " addTagNoSave=" + addTagNoSave;
    }
}
