package net.nestworld.diagnostics.journal;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Entry point for the Integrity server mod: asks the item journal module (if any) to add its files
 * to a player report directory. Mods call it reflectively so that they still run without Core.
 *
 * <pre>
 * Does:
 *   - call the subscribed module's ReportExporter on the CALLER's thread (the mod's report I/O thread)
 *   - keep only known file names within their size limits; delete anything else the exporter wrote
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

    private IntegrityReports() {}

    /** @return names of accepted files in {@code directory}, sorted; empty when nothing was added */
    public static Set<String> export(UUID player, Path directory) {
        JournalTap tap = JournalTap.current();
        Set<String> accepted = new TreeSet<>();
        if (tap == null || player == null || directory == null) return accepted;
        try {
            if (!Files.isDirectory(directory, LinkOption.NOFOLLOW_LINKS)) return accepted;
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
        return accepted;
    }

    private static Set<String> list(Path directory) throws IOException {
        Set<String> names = new TreeSet<>();
        try (var files = Files.list(directory)) {
            files.forEach(file -> names.add(file.getFileName().toString()));
        }
        return names;
    }
}
