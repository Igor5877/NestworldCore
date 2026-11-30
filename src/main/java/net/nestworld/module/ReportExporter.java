package net.nestworld.module;

import java.io.IOException;
import java.nio.file.Path;
import java.util.Set;
import java.util.UUID;

/**
 * Writes a module's diagnostic files for one player report into a directory Core provides.
 * Core calls it on the reporting mod's I/O thread, never on a game thread. Core accepts only the
 * returned file names it knows (item-journal.jsonl, server-log.jsonl), checks their size and
 * deletes anything else the exporter created.
 */
@FunctionalInterface
public interface ReportExporter {
    /** @return names of the files written into {@code directory} */
    Set<String> export(UUID player, Path directory) throws IOException;
}
