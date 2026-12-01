package dev.nestworld.integrityserver;

import com.google.gson.stream.JsonWriter;
import net.nestworld.module.ItemJournalEvent;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static net.nestworld.module.ItemJournalEvent.NONE;

/**
 * Writes item-journal.jsonl (schema 2) and server-log.jsonl for one player report, in the format
 * the Azuriom plugin reads (azuriom/nestworld-integrity/README.md, "Файли діагностики у звіті").
 * Since 1.1.0 rows may carry {@code source} and {@code detail} (external {@code <source>:<KIND>} events,
 * MENU_OPEN / MENU_CLOSE with {@code containerId}); readers ignore unknown kinds and keys.
 *
 * Transaction bounds are INFERRED: an inventory action packet opens a transaction and the changes
 * the server showed for that player within {@link #WINDOW_TICKS} ticks belong to it. The header
 * says so, and {@code thread} is the thread that observed a change, not necessarily the one that
 * made it. Lost observations become holes in {@code seq}, which the site reports as missing data.
 */
final class ReportWriter {
    static final long REPORT_TICKS = 6000;
    static final long WINDOW_TICKS = 3;
    static final int MAX_JOURNAL_ROWS = 1900;
    static final int MAX_JOURNAL_BYTES = 250 * 1024;
    static final int MAX_LOG_ROWS = 1000;
    static final int MAX_LOG_BYTES = 120 * 1024;
    private static final Set<String> ACTIONS = Set.of("CONTAINER_CLICK", "CONTAINER_CLOSE", "PLACE_RECIPE", "CREATIVE_SLOT");
    private static final Set<String> CHANGES = Set.of("SLOT", "DROP", "PICKUP", "CRAFT");

    private final JournalBuffer buffer;

    ReportWriter(JournalBuffer buffer) { this.buffer = buffer; }

    Set<String> export(UUID player, Path directory) throws IOException {
        List<JournalBuffer.Entry> entries = buffer.snapshot();
        long newest = 0;
        for (var entry : entries) if (!entry.isMarker()) newest = Math.max(newest, entry.event().tick());
        long from = Math.max(0, newest - REPORT_TICKS);

        Set<String> written = new LinkedHashSet<>();
        write(directory.resolve("item-journal.jsonl"), journal(player, entries, from, newest));
        written.add("item-journal.jsonl");
        String log = log(entries, from, newest);
        if (log != null) {
            write(directory.resolve("server-log.jsonl"), log);
            written.add("server-log.jsonl");
        }
        return written;
    }

    // ---- item journal ----------------------------------------------------------------------------

    /** A row to write; {@code seq} is assigned at the end so that markers become holes. */
    private record Row(ItemJournalEvent event, String kind, String tx, long tick, boolean hole, long lost) {}

    String journal(UUID player, List<JournalBuffer.Entry> entries, long from, long to) throws IOException {
        // Pass 1: Core-bounded clicks of this player (stage B hook) and the chunks this player touched.
        Map<String, String> coreClicks = new HashMap<>();
        Set<Long> chunks = new HashSet<>();
        for (var entry : entries) {
            if (entry.isMarker()) continue;
            ItemJournalEvent e = entry.event();
            if (e.tick() < from || !player.equals(e.player())) continue;
            if (e.kind().equals("TX_START") && e.txId() != null) coreClicks.putIfAbsent(e.stateId() + "|" + e.slot(), e.txId());
            if (e.hasChunk()) chunks.add(((long) e.chunkX() << 32) ^ (e.chunkZ() & 0xffffffffL));
        }

        List<Row> rows = new ArrayList<>();
        long lost = 0;
        boolean coreBounds = false, inferredBounds = false;
        Set<String> mailboxIds = new HashSet<>();
        String tx = null;
        long txTick = 0, lastChange = 0;
        int txNumber = 0;
        for (var entry : entries) {
            if (entry.isMarker()) {
                rows.add(new Row(null, null, null, 0, true, entry.lost()));
                lost += entry.lost();
                continue;
            }
            ItemJournalEvent e = entry.event();
            if (e.tick() < from) continue;
            boolean mine = player.equals(e.player());
            boolean global = e.player() == null && (e.kind().equals("CHUNK") || e.kind().equals("HEARTBEAT")
                    || ((e.kind().equals("MUTATE") || e.kind().startsWith("MAILBOX_")) && e.hasChunk()
                        && chunks.contains(((long) e.chunkX() << 32) ^ (e.chunkZ() & 0xffffffffL)))
                    || (e.kind().equals("MAILBOX_RECEIVE") && mailboxIds.contains(e.txId())));
            if (!mine && !global) continue;
            if (e.kind().equals("MAILBOX_SEND") && e.txId() != null) mailboxIds.add(e.txId());

            if (tx != null && e.tick() > txTick + WINDOW_TICKS) {
                rows.add(new Row(null, "TX_COMMIT", tx, Math.max(lastChange, txTick), false, 0));
                tx = null;
            }
            if (e.txId() != null) {
                // Core-bounded row: keep its own transaction id.
                if (e.kind().equals("TX_START")) coreBounds = true;
                rows.add(new Row(e, e.kind(), e.txId(), e.tick(), false, 0));
                continue;
            }
            if (mine && e.kind().equals("PACKET") && ACTIONS.contains(e.packetType())) {
                String core = e.packetType().equals("CONTAINER_CLICK") ? coreClicks.get(e.stateId() + "|" + e.slot()) : null;
                if (core != null) {
                    rows.add(new Row(e, "PACKET", core, e.tick(), false, 0));
                    continue;
                }
                if (tx != null) rows.add(new Row(null, "TX_COMMIT", tx, Math.max(lastChange, txTick), false, 0));
                inferredBounds = true;
                tx = "t" + e.tick() + "-" + (++txNumber);
                txTick = e.tick();
                lastChange = e.tick();
                rows.add(new Row(null, "TX_START", tx, e.tick(), false, 0));
                rows.add(new Row(e, "PACKET", tx, e.tick(), false, 0));
                continue;
            }
            boolean change = mine && CHANGES.contains(e.kind());
            if (change && tx != null) lastChange = e.tick();
            rows.add(new Row(e, e.kind(), change ? tx : null, e.tick(), false, 0));
        }
        if (tx != null && to > txTick + WINDOW_TICKS) rows.add(new Row(null, "TX_COMMIT", tx, Math.max(lastChange, txTick), false, 0));
        final String bounds = coreBounds && inferredBounds ? "MIXED" : coreBounds ? "CORE" : "INFERRED";

        // Keep the newest rows that fit; holes at the very start carry no information.
        int start = Math.max(0, rows.size() - MAX_JOURNAL_ROWS);
        while (start < rows.size() && rows.get(start).hole()) start++;
        List<Row> kept = rows.subList(start, rows.size());
        long first = kept.stream().filter(r -> !r.hole()).mapToLong(Row::tick).min().orElse(from);

        final long droppedTotal = lost;
        StringBuilder out = new StringBuilder();
        out.append(line(w -> {
            w.name("schema").value(2);
            w.name("player").value(player.toString());
            w.name("fromTick").value(first);
            w.name("toTick").value(Math.max(first, to));
            w.name("dropped").value(droppedTotal);
            w.name("heartbeatTicks").value(20);
            w.name("txBoundaries").value(bounds);
            w.name("threadMeaning").value("OBSERVER");
        }));
        long seq = 0;
        List<String> numbered = new ArrayList<>(kept.size());
        for (Row row : kept) {
            if (row.hole()) {
                seq++; // one missing number marks the gap
                continue;
            }
            long number = ++seq;
            numbered.add(line(w -> row(w, number, row)));
        }
        // Keep the newest lines that fit the byte budget.
        long budget = MAX_JOURNAL_BYTES - bytes(out);
        int begin = numbered.size();
        while (begin > 0 && budget - bytes(numbered.get(begin - 1)) >= 0) budget -= bytes(numbered.get(--begin));
        StringBuilder body = new StringBuilder();
        for (int i = begin; i < numbered.size(); i++) body.append(numbered.get(i));
        return out.append(body).toString();
    }

    private static void row(JsonWriter w, long seq, Row row) throws IOException {
        w.name("seq").value(seq);
        w.name("tick").value(row.tick());
        w.name("kind").value(row.kind());
        if (row.tx() != null) w.name("txId").value(row.tx());
        ItemJournalEvent e = row.event();
        if (e == null) {
            if (row.kind().equals("TX_COMMIT")) w.name("reason").value("inferred_window");
            return;
        }
        string(w, "reason", e.reason());
        string(w, "thread", e.thread());
        string(w, "dim", e.dim());
        if (e.hasPosition()) {
            w.name("pos").beginArray().value(e.x()).value(e.y()).value(e.z()).endArray();
        }
        if (e.hasChunk()) w.name("chunk").beginArray().value(e.chunkX()).value(e.chunkZ()).endArray();
        string(w, "chunkState", e.chunkState());
        if (row.kind().equals("PACKET")) {
            w.name("packet").beginObject();
            w.name("type").value(e.packetType());
            number(w, "containerId", e.containerId());
            number(w, "stateId", e.stateId());
            number(w, "slot", e.slot());
            number(w, "button", e.button());
            string(w, "clickType", e.clickType());
            w.name("arrivedTick").value(e.tick());
            w.endObject();
            return;
        }
        if (row.kind().startsWith("MAILBOX_")) string(w, "region", e.message());
        string(w, "container", e.container());
        number(w, "slot", e.slot());
        string(w, "item", e.item());
        number(w, "before", e.before());
        number(w, "after", e.after());
        string(w, "nbtHash", e.nbtHash());
        if (row.kind().startsWith("MENU_")) number(w, "containerId", e.containerId());
        // External events ("<source>:<KIND>") and MENU_* rows; null on every other Core row.
        string(w, "source", e.source());
        string(w, "detail", e.detail());
    }

    // ---- server log ------------------------------------------------------------------------------

    String log(List<JournalBuffer.Entry> entries, long from, long to) throws IOException {
        List<ItemJournalEvent> lines = new ArrayList<>();
        long lost = 0;
        for (var entry : entries) {
            if (entry.isMarker()) {
                lost += entry.lost();
                continue;
            }
            var e = entry.event();
            if (e.tick() >= from && (e.kind().equals("LOG") || e.kind().equals("COMMAND"))) lines.add(e);
        }
        if (lines.isEmpty()) return null;
        if (lines.size() > MAX_LOG_ROWS) lines = lines.subList(lines.size() - MAX_LOG_ROWS, lines.size());
        final long dropped = lost;
        StringBuilder out = new StringBuilder(line(w -> {
            w.name("schema").value(1);
            w.name("fromTick").value(from);
            w.name("toTick").value(to);
            w.name("dropped").value(dropped);
        }));
        for (var e : lines) {
            String text = line(w -> {
                w.name("tick").value(e.tick());
                w.name("kind").value(e.kind());
                string(w, "level", e.level());
                string(w, "logger", e.logger());
                string(w, "thread", e.thread());
                string(w, "actor", e.actor());
                w.name("message").value(e.message() == null || e.message().isEmpty() ? "-" : e.message());
            });
            if (bytes(out) + bytes(text) > MAX_LOG_BYTES) break;
            out.append(text);
        }
        return out.toString();
    }

    // ---- helpers ---------------------------------------------------------------------------------

    @FunctionalInterface private interface Fields { void write(JsonWriter writer) throws IOException; }

    private static String line(Fields fields) throws IOException {
        StringWriter text = new StringWriter();
        try (JsonWriter writer = new JsonWriter(text)) {
            writer.setHtmlSafe(true);
            writer.beginObject();
            fields.write(writer);
            writer.endObject();
        }
        return text.append('\n').toString();
    }

    private static long bytes(CharSequence text) {
        return text.toString().getBytes(StandardCharsets.UTF_8).length;
    }

    private static void string(JsonWriter w, String name, String value) throws IOException {
        if (value != null) w.name(name).value(value);
    }

    private static void number(JsonWriter w, String name, int value) throws IOException {
        if (value != NONE) w.name(name).value(value);
    }

    private static void write(Path target, String content) throws IOException {
        Path temp = Files.createTempFile(target.getParent(), ".journal-", ".tmp");
        try {
            Files.writeString(temp, content, StandardCharsets.UTF_8);
            Files.move(temp, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
        } finally {
            Files.deleteIfExists(temp);
        }
    }
}
