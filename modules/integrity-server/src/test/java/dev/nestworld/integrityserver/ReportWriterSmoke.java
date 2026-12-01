package dev.nestworld.integrityserver;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.nestworld.module.ItemJournalEvent;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static net.nestworld.module.ItemJournalEvent.NONE;

/** Plain-Java checks for the report files; run with ./gradlew :integrity-journal-module:journalSmoke. */
public final class ReportWriterSmoke {
    private static int failures;
    private static final UUID PLAYER = UUID.fromString("11111111-2222-4333-8444-555555555555");
    private static final UUID OTHER = UUID.fromString("99999999-8888-4777-8666-555555555555");

    public static void main(String[] args) throws Exception {
        JournalBuffer buffer = new JournalBuffer(1000);
        List<ItemJournalEvent> batch = new ArrayList<>();
        for (long t = 1000; t <= 1200; t += 20) batch.add(heartbeat(t));
        batch.add(packet(PLAYER, 1100, "CONTAINER_CLICK", 17, "QUICK_MOVE"));
        batch.add(slot(PLAYER, 1101, "minecraft:chest", 1024, 64, -512, 3, "minecraft:diamond", 32, 0, "Server thread"));
        batch.add(slot(PLAYER, 1101, "player", NONE, NONE, NONE, 12, "minecraft:diamond", 0, 32, "Server thread"));
        batch.add(slot(OTHER, 1101, "minecraft:chest", 1, 2, 3, 0, "minecraft:dirt", 0, 64, "Server thread"));
        batch.add(chunk(1102, 64, -32, "SAVING"));
        batch.add(log(1105, "ERROR", "appeng.core.AELog", "bad </script><script>alert(1)</script>\nline2"));
        batch.add(command(1106, PLAYER, "TestPlayer", "/home base"));
        buffer.deliver(batch, 0);
        // Core dropped 3 observations, then delivery continued.
        buffer.deliver(List.of(packet(PLAYER, 1150, "CONTAINER_CLICK", 18, "PICKUP"), heartbeat(1220)), 3);

        Path dir = Files.createTempDirectory("journal-smoke");
        try {
            Set<String> files = new ReportWriter(buffer).export(PLAYER, dir);
            check(files.equals(Set.of("item-journal.jsonl", "server-log.jsonl")), "both files written");
            List<JsonObject> rows = new ArrayList<>();
            for (String line : Files.readAllLines(dir.resolve("item-journal.jsonl"))) rows.add(JsonParser.parseString(line).getAsJsonObject());
            JsonObject header = rows.get(0);
            check(header.get("schema").getAsInt() == 2 && header.get("txBoundaries").getAsString().equals("INFERRED"), "schema 2 header, inferred bounds");
            check(header.get("dropped").getAsLong() == 3, "dropped count in header");
            check(rows.stream().noneMatch(r -> r.has("item") && r.get("item").getAsString().equals("minecraft:dirt")), "other player's rows excluded");
            JsonObject start = find(rows, "TX_START");
            JsonObject commit = find(rows, "TX_COMMIT");
            check(start != null && commit != null && start.get("txId").getAsString().equals(commit.get("txId").getAsString()), "click opens and closes one transaction");
            long inTx = rows.stream().filter(r -> r.has("txId") && r.get("txId").getAsString().equals(start.get("txId").getAsString())
                    && r.get("kind").getAsString().equals("SLOT")).count();
            check(inTx == 2, "both slot changes belong to the click");
            JsonObject packet = find(rows, "PACKET");
            check(packet.getAsJsonObject("packet").get("clickType").getAsString().equals("QUICK_MOVE")
                    && packet.getAsJsonObject("packet").get("stateId").getAsInt() == 17, "packet fields kept");
            JsonObject chest = rows.stream().filter(r -> r.has("container") && r.get("container").getAsString().equals("minecraft:chest")).findFirst().orElseThrow();
            check(chest.getAsJsonArray("pos").get(2).getAsInt() == -512 && chest.getAsJsonArray("chunk").get(1).getAsInt() == -32, "position and chunk written");
            boolean hole = false;
            for (int i = 2; i < rows.size(); i++) {
                if (rows.get(i).get("seq").getAsLong() != rows.get(i - 1).get("seq").getAsLong() + 1) hole = true;
            }
            check(hole, "dropped observations leave a hole in seq");
            List<String> log = Files.readAllLines(dir.resolve("server-log.jsonl"));
            check(log.size() == 3, "log header plus error and command");
            check(!log.get(1).contains("<script>") && JsonParser.parseString(log.get(1)).getAsJsonObject().get("message").getAsString().contains("<script>"),
                    "log text is escaped in JSON and survives parsing");
            check(Files.size(dir.resolve("item-journal.jsonl")) <= ReportWriter.MAX_JOURNAL_BYTES, "journal within size limit");

            // A busy server: the newest rows that fit are kept.
            JournalBuffer big = new JournalBuffer(20_000);
            List<ItemJournalEvent> many = new ArrayList<>();
            for (int i = 0; i < 9000; i++) many.add(slot(PLAYER, 2000 + i / 10, "player", NONE, NONE, NONE, i % 36, "minecraft:stone", 0, 1, "Server thread"));
            big.deliver(many, 0);
            Path dir2 = Files.createTempDirectory("journal-smoke-big");
            new ReportWriter(big).export(PLAYER, dir2);
            List<String> bigRows = Files.readAllLines(dir2.resolve("item-journal.jsonl"));
            check(bigRows.size() - 1 <= ReportWriter.MAX_JOURNAL_ROWS && Files.size(dir2.resolve("item-journal.jsonl")) <= ReportWriter.MAX_JOURNAL_BYTES,
                    "row and byte limits hold");
            check(JsonParser.parseString(bigRows.get(bigRows.size() - 1)).getAsJsonObject().get("tick").getAsLong() == 2899, "newest rows kept");

            // Stage B: Core-bounded click, two mutating threads at the chest, a rejected click.
            JournalBuffer staged = new JournalBuffer(1000);
            List<ItemJournalEvent> b2 = new ArrayList<>();
            for (long t = 1000; t <= 1200; t += 20) b2.add(heartbeat(t));
            b2.add(packet(PLAYER, 1100, "CONTAINER_CLICK", 17, "QUICK_MOVE"));
            b2.add(core("TX_START", PLAYER, 1100, "c1", null, 17, 3));
            b2.add(withTx(slot(PLAYER, 1100, "minecraft:chest", 1024, 64, -512, 3, "minecraft:diamond", 32, 0, "Server thread"), "c1"));
            b2.add(withTx(slot(PLAYER, 1100, "player", NONE, NONE, NONE, 0, "minecraft:diamond", 0, 32, "Server thread"), "c1"));
            b2.add(mutate(1100, 1024, 64, -512, "Server thread"));
            b2.add(mutate(1100, 1024, 64, -512, "Region 4"));
            b2.add(mutate(1100, 5000, 64, 5000, "Region 9"));
            b2.add(core("TX_COMMIT", PLAYER, 1100, "c1", null, NONE, NONE));
            b2.add(core("TX_START", PLAYER, 1150, "c2", null, 18, 99));
            b2.add(core("TX_ROLLBACK", PLAYER, 1150, "c2", "invalid_slot", NONE, NONE));
            staged.deliver(b2, 0);
            Path dir3 = Files.createTempDirectory("journal-smoke-core");
            new ReportWriter(staged).export(PLAYER, dir3);
            List<JsonObject> core = new ArrayList<>();
            for (String line : Files.readAllLines(dir3.resolve("item-journal.jsonl"))) core.add(JsonParser.parseString(line).getAsJsonObject());
            check(core.get(0).get("txBoundaries").getAsString().equals("CORE"), "Core-bounded header");
            JsonObject corePacket = find(core, "PACKET");
            check(corePacket != null && corePacket.get("txId").getAsString().equals("c1"), "packet joined to the Core transaction");
            check(core.stream().filter(r -> r.has("kind") && r.get("kind").getAsString().equals("MUTATE")).count() == 2, "MUTATE rows only near the player's chests");
            JsonObject rollback = find(core, "TX_ROLLBACK");
            check(rollback != null && rollback.get("reason").getAsString().equals("invalid_slot"), "rollback reason kept");
            check(core.stream().noneMatch(r -> r.has("txId") && r.get("txId").getAsString().startsWith("t")), "no inferred transaction when Core bounds exist");

            // 1.1.0: MENU_OPEN with the right-clicked block, an external AE2 event with source and detail.
            JournalBuffer menus = new JournalBuffer(1000);
            List<ItemJournalEvent> b4 = new ArrayList<>();
            for (long t = 1000; t <= 1200; t += 20) b4.add(heartbeat(t));
            b4.add(new ItemJournalEvent("MENU_OPEN", PLAYER, 1100, "Region 4", "minecraft:overworld", 10, 64, -20, 0, -2, null,
                    "ae2:crafting_terminal", NONE, null, NONE, NONE, null, null, 7, NONE, NONE, null, null, null, null, null, null, null,
                    null, "menu=ae2:crafting_terminal;class=CraftingTermMenu;block=ae2:cable_bus;be=CableBusBlockEntity;face=north"));
            b4.add(new ItemJournalEvent("ae2:ME_INSERT", PLAYER, 1101, "Region 4", "minecraft:overworld", 10, 64, -20, 0, -2, null,
                    "me_storage", NONE, "minecraft:iron_ingot", 64, 0, null, null, NONE, NONE, NONE, null, null, null, null, null, null, null,
                    "ae2", "thread=Region 4;grid=17;mounted=0"));
            b4.add(new ItemJournalEvent("MENU_CLOSE", PLAYER, 1105, "Server thread", "minecraft:overworld", NONE, NONE, NONE, NONE, NONE, null,
                    "ae2:crafting_terminal", NONE, null, NONE, NONE, null, null, 7, NONE, NONE, null, null, null, null, null, null, null,
                    null, "menu=ae2:crafting_terminal;class=CraftingTermMenu"));
            menus.deliver(b4, 0);
            Path dir4 = Files.createTempDirectory("journal-smoke-menu");
            new ReportWriter(menus).export(PLAYER, dir4);
            List<JsonObject> m = new ArrayList<>();
            for (String line : Files.readAllLines(dir4.resolve("item-journal.jsonl"))) m.add(JsonParser.parseString(line).getAsJsonObject());
            JsonObject open = find(m, "MENU_OPEN");
            check(open != null && open.get("container").getAsString().equals("ae2:crafting_terminal") && open.get("containerId").getAsInt() == 7
                    && open.get("thread").getAsString().equals("Region 4") && open.getAsJsonArray("pos").get(0).getAsInt() == 10
                    && open.get("detail").getAsString().contains("be=CableBusBlockEntity") && !open.has("source"), "MENU_OPEN row with block and detail");
            JsonObject close = find(m, "MENU_CLOSE");
            check(close != null && close.get("containerId").getAsInt() == 7 && !close.has("pos"), "MENU_CLOSE row without position");
            JsonObject external = find(m, "ae2:ME_INSERT");
            check(external != null && external.get("source").getAsString().equals("ae2") && external.get("detail").getAsString().equals("thread=Region 4;grid=17;mounted=0")
                    && external.get("before").getAsInt() == 64 && external.get("after").getAsInt() == 0 && !external.has("txId"), "external event keeps source, detail and amounts");
            check(m.stream().filter(r -> r.has("kind") && r.get("kind").getAsString().equals("HEARTBEAT")).noneMatch(r -> r.has("source") || r.has("detail")),
                    "Core rows carry no source/detail");
        } finally {
            try (var walk = Files.walk(dir)) { walk.sorted(java.util.Comparator.reverseOrder()).forEach(p -> p.toFile().delete()); }
        }
        System.out.println(failures == 0 ? "ALL PASSED" : failures + " FAILED");
        if (failures != 0) System.exit(1);
    }

    private static JsonObject find(List<JsonObject> rows, String kind) {
        return rows.stream().filter(r -> r.has("kind") && r.get("kind").getAsString().equals(kind)).findFirst().orElse(null);
    }

    private static void check(boolean ok, String name) {
        System.out.println((ok ? "PASS " : "FAIL ") + name);
        if (!ok) failures++;
    }

    private static ItemJournalEvent core(String kind, UUID player, long tick, String tx, String reason, int state, int slot) {
        return new ItemJournalEvent(kind, player, tick, "Server thread", null, NONE, NONE, NONE, NONE, NONE, null,
                null, slot, null, NONE, NONE, null, "CONTAINER_CLICK", 0, state, 0, "QUICK_MOVE", null, null, null, null, tx, reason, null, null);
    }

    private static ItemJournalEvent mutate(long tick, int x, int y, int z, String thread) {
        return new ItemJournalEvent("MUTATE", null, tick, thread, "minecraft:overworld", x, y, z, x >> 4, z >> 4, null,
                null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null, null, null, null, null, null, null, null, null);
    }

    private static ItemJournalEvent withTx(ItemJournalEvent e, String tx) {
        return new ItemJournalEvent(e.kind(), e.player(), e.tick(), e.thread(), e.dim(), e.x(), e.y(), e.z(), e.chunkX(), e.chunkZ(),
                e.chunkState(), e.container(), e.slot(), e.item(), e.before(), e.after(), e.nbtHash(), e.packetType(), e.containerId(),
                e.stateId(), e.button(), e.clickType(), e.level(), e.logger(), e.actor(), e.message(), tx, e.reason(), e.source(), e.detail());
    }

    private static ItemJournalEvent heartbeat(long tick) {
        return new ItemJournalEvent("HEARTBEAT", null, tick, "Server thread", null, NONE, NONE, NONE, NONE, NONE, null,
                null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null, null, null, null, null, null, null, null, null);
    }

    private static ItemJournalEvent packet(UUID player, long tick, String type, int state, String click) {
        return new ItemJournalEvent("PACKET", player, tick, "Netty Server IO #1", null, NONE, NONE, NONE, NONE, NONE, null,
                null, 3, null, NONE, NONE, null, type, 2, state, 0, click, null, null, null, null, null, null, null, null);
    }

    private static ItemJournalEvent slot(UUID player, long tick, String container, int x, int y, int z, int slot,
                                         String item, int before, int after, String thread) {
        boolean pos = x != NONE;
        return new ItemJournalEvent("SLOT", player, tick, thread, pos ? "minecraft:overworld" : null, x, y, z,
                pos ? x >> 4 : NONE, pos ? z >> 4 : NONE, null, container, slot, item, before, after, null,
                null, NONE, NONE, NONE, null, null, null, null, null, null, null, null, null);
    }

    private static ItemJournalEvent chunk(long tick, int cx, int cz, String state) {
        return new ItemJournalEvent("CHUNK", null, tick, "Region 4", "minecraft:overworld", NONE, NONE, NONE, cx, cz, state,
                null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null, null, null, null, null, null, null, null, null);
    }

    private static ItemJournalEvent log(long tick, String level, String logger, String message) {
        return new ItemJournalEvent("LOG", null, tick, "Region 4", null, NONE, NONE, NONE, NONE, NONE, null,
                null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null, level, logger, null, message, null, null, null, null);
    }

    private static ItemJournalEvent command(long tick, UUID player, String actor, String text) {
        return new ItemJournalEvent("COMMAND", player, tick, "Server thread", null, NONE, NONE, NONE, NONE, NONE, null,
                null, NONE, null, NONE, NONE, null, null, NONE, NONE, NONE, null, null, null, actor, text, null, null, null, null);
    }
}
