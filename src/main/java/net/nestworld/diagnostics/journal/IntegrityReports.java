package net.nestworld.diagnostics.journal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Pattern;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.server.ServerLifecycleHooks;
import net.nestworld.inspect.ReportSections;

/**
 * Entry point for the Integrity server mod: asks the item journal module (if any) to add its files
 * to a player report directory. Mods call it reflectively so that they still run without Core.
 *
 * <pre>
 * Does:
 *   - call the subscribed module's ReportExporter on the CALLER's thread (the mod's report I/O thread)
 *   - keep only known file names within their size limits; delete anything else the exporter wrote
 *   - then add the read-only report sections (ReportSections.collect, 50/150 ms, 64 KiB) as
 *     report-<id>.json files: at most {@link #MAX_SECTION_FILES}, each at most {@link #MAX_SECTION_BYTES};
 *     the caller waits at most {@link #SECTIONS_WAIT_MS} ms, a late result is dropped (missing = unknown)
 * Does NOT:
 *   - run on a game thread, create the directory, or follow symlinks
 * Failure:
 *   no subscription, exporter exception or invalid output -> empty result; the report is saved anyway
 * </pre>
 */
public final class IntegrityReports {
    private static final Logger LOGGER = LoggerFactory.getLogger(IntegrityReports.class);
    /** File name -> maximum size the Azuriom plugin accepts. */
    public static final Map<String, Long> FILES = Map.of(
            "item-journal.jsonl", 256L * 1024,
            "server-log.jsonl", 128L * 1024);
    /** Report section files: {@code report-<section id>.json}, e.g. report-ae2.netdiag.json. */
    public static final Pattern SECTION_FILE = Pattern.compile("report-[a-z0-9._-]{1,64}\\.json");
    public static final long MAX_SECTION_BYTES = 64L * 1024;
    public static final int MAX_SECTION_FILES = 8;
    public static final long SECTIONS_WAIT_MS = 400;

    private IntegrityReports() {}

    /** @return names of accepted files in {@code directory}, sorted; empty when nothing was added */
    public static Set<String> export(UUID player, Path directory) {
        JournalTap tap = JournalTap.current();
        Set<String> accepted = new TreeSet<>();
        if (player == null || directory == null) return accepted;
        if (tap != null) exportJournal(tap, player, directory, accepted);
        accepted.addAll(exportSections(player, directory));
        return accepted;
    }

    private static void exportJournal(JournalTap tap, UUID player, Path directory, Set<String> accepted) {
        try {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return;
            Set<String> before = list(directory);
            Set<String> written = tap.exporter.export(player, directory);
            for (String name : list(directory)) {
                if (before.contains(name)) continue;
                Path file = directory.resolve(name);
                Long limit = FILES.get(name);
                boolean ok = limit != null && written != null && written.contains(name)
                        && Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS) && Files.size(file) <= limit;
                if (ok) accepted.add(name);
                else Files.deleteIfExists(file);
            }
        } catch (IOException | RuntimeException error) {
            LOGGER.warn("Item journal export failed; the report is saved without journal files", error);
        }
    }

    /** True when {@code name} is a file this class may add to a report. */
    public static boolean acceptedName(String name) {
        return name != null && (FILES.containsKey(name) || SECTION_FILE.matcher(name).matches());
    }

    /**
     * Writes the read-only report sections (docs/contracts/ReportSections.md) as {@code report-<id>.json}.
     * Call from a report I/O thread: it waits up to {@link #SECTIONS_WAIT_MS} ms for the server thread.
     * On the server thread itself the sections run inline (no wait). Never throws.
     *
     * @return names of the files written, sorted; empty on timeout, without a server or on any failure
     */
    public static Set<String> exportSections(UUID player, Path directory) {
        Set<String> written = new TreeSet<>();
        if (player == null || directory == null) return written;
        try {
            MinecraftServer server = ServerLifecycleHooks.getCurrentServer();
            if (server == null || !Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return written;
            Map<String, String> sections;
            try {
                sections = ReportSections.collect(server, player, ReportSections.DEFAULT_PER_SECTION_MS,
                        ReportSections.DEFAULT_TOTAL_MS, ReportSections.DEFAULT_MAX_BYTES)
                        .get(SECTIONS_WAIT_MS, TimeUnit.MILLISECONDS);
            } catch (TimeoutException late) {
                LOGGER.debug("Report sections not ready within {} ms; the report is saved without them", SECTIONS_WAIT_MS);
                return written;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return written;
            } catch (java.util.concurrent.ExecutionException impossible) {
                // collect never completes exceptionally; treat as missing data
                LOGGER.debug("Report sections failed", impossible);
                return written;
            }
            if (sections == null) return written;
            for (var entry : sections.entrySet()) {
                if (written.size() >= MAX_SECTION_FILES) {
                    LOGGER.debug("Report sections over the limit of {} files; the rest are skipped", MAX_SECTION_FILES);
                    break;
                }
                String name = sectionFileName(entry.getKey());
                if (name == null || written.contains(name) || entry.getValue() == null) continue;
                byte[] bytes = entry.getValue().getBytes(StandardCharsets.UTF_8);
                if (bytes.length > MAX_SECTION_BYTES) continue;
                Path target = directory.resolve(name);
                if (Files.exists(target, LinkOption.NOFOLLOW_LINKS)) continue;
                Path temp = Files.createTempFile(directory, ".section-", ".tmp");
                try {
                    Files.write(temp, bytes);
                    Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE);
                    written.add(name);
                } finally {
                    Files.deleteIfExists(temp);
                }
            }
        } catch (IOException | RuntimeException | LinkageError error) {
            LOGGER.debug("Report sections were not added to the report", error);
        }
        return written;
    }

    /** {@code ae2.netdiag} -> {@code report-ae2.netdiag.json}; null when nothing usable is left. */
    static String sectionFileName(String id) {
        if (id == null) return null;
        String clean = id.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9._-]", "");
        if (clean.isEmpty() || clean.length() > 64 || clean.chars().allMatch(c -> c == '.')) return null;
        String name = "report-" + clean + ".json";
        return SECTION_FILE.matcher(name).matches() ? name : null;
    }

    private static Set<String> list(Path directory) throws IOException {
        Set<String> names = new TreeSet<>();
        try (var files = Files.list(directory)) {
            files.forEach(file -> names.add(file.getFileName().toString()));
        }
        return names;
    }
}
