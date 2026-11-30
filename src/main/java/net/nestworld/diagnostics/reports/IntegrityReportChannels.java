package net.nestworld.diagnostics.reports;

import net.minecraft.network.Connection;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerPlayer;
import net.minecraftforge.network.NetworkDirection;
import net.minecraftforge.network.NetworkEvent;
import net.minecraftforge.network.NetworkRegistry;
import net.minecraftforge.network.simple.SimpleChannel;
import net.nestworld.module.PlayerReport;
import net.nestworld.module.PlayerReportReply;
import net.nestworld.module.PlayerReportSink;
import net.nestworld.module.ReportClock;
import net.nestworld.module.ReportClockSource;

import java.util.LinkedHashMap;
import java.util.Set;
import java.util.UUID;
import java.util.WeakHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;

/**
 * Server side of the NestWorld Integrity network protocol, owned by Core so that a module (loaded at
 * server start, after Forge closed channel registration) can receive player reports.
 *
 * <pre>
 * Responsibility:
 *   Register nestworld_integrity:reports, :timeline and :freezes with the exact wire format of the
 *   Integrity client 0.6.0, validate what arrives and hand it to the subscribed module.
 * Does:
 *   - bound every string and byte array while decoding (same limits as the client)
 *   - stage a timeline / freeze attachment per connection for 20 s, at most 64 staged connections
 *   - take the player's UUID and name from the server session, never from the packet
 *   - answer a report with a refusal when no module is subscribed or the module fails
 *   - throttle clock probes to one per 4 s per connection
 * Does NOT:
 *   - store anything, call a module off the server thread, or block on the module's work
 * Threading:
 *   Packets are handled on the server thread (consumerMainThread). Replies may be sent from any thread.
 * Lifecycle:
 *   register() once from ForgeMod on a dedicated server (the client mod owns these channels on clients);
 *   subscribe() per server through ModuleContext.registerPlayerReports; closed with the module.
 * Failure:
 *   module sink/clock throws -> module failed through the callback, the player gets a refusal.
 * </pre>
 */
public final class IntegrityReportChannels {
    private static final String VERSION = "1";
    private static final long STAGE_NS = TimeUnit.SECONDS.toNanos(20);
    private static final long PROBE_NS = TimeUnit.SECONDS.toNanos(4);
    private static final int MAX_TIMELINE = 24_000, MAX_FREEZES = 24_000;
    private static final Set<String> CATEGORIES = Set.of("UNKNOWN", "GRAPHICS", "INVENTORY", "PERFORMANCE",
            "WORLD", "NETWORK", "MOD", "OTHER");

    private static SimpleChannel reports, timeline, freezes;
    private static volatile Subscription subscription;
    private static final LinkedHashMap<Connection, Staged> STAGED_TIMELINE = new LinkedHashMap<>();
    private static final LinkedHashMap<Connection, Staged> STAGED_FREEZES = new LinkedHashMap<>();
    private static final WeakHashMap<Connection, Long> PROBES = new WeakHashMap<>();

    private record Staged(UUID attempt, byte[] bytes, long received) {}
    record Submission(UUID attempt, UUID reportId, String category, String title, String steps, String expected, String actual) {}
    record Receipt(UUID attempt, boolean accepted, String number, String message) {}
    record Attachment(UUID attempt, byte[] compressed) {}
    record Probe(UUID id) {}
    record Clock(UUID probe, UUID boot, long tick, long received, long sent) {}
    record Grant(UUID attempt, UUID player, String token) {}
    record Freezes(UUID attempt, byte[] compressed) {}

    public static final class Subscription implements AutoCloseable {
        private final PlayerReportSink sink;
        private final ReportClockSource clock;
        private final BiConsumer<String, Throwable> failure;
        private volatile boolean open = true;

        private Subscription(PlayerReportSink sink, ReportClockSource clock, BiConsumer<String, Throwable> failure) {
            this.sink = sink;
            this.clock = clock;
            this.failure = failure;
        }

        @Override public void close() {
            open = false;
            synchronized (IntegrityReportChannels.class) {
                if (subscription == this) subscription = null;
            }
        }
    }

    private IntegrityReportChannels() {}

    public static synchronized Subscription subscribe(PlayerReportSink sink, ReportClockSource clock, BiConsumer<String, Throwable> failure) {
        if (reports == null) return null; // not a dedicated server, channels belong to the client mod
        if (subscription != null && subscription.open) return null;
        subscription = new Subscription(sink, clock, failure);
        return subscription;
    }

    /** Dedicated server only, during mod construction (Forge closes channel registration afterwards). */
    public static synchronized void register() {
        if (reports != null) return;
        reports = NetworkRegistry.newSimpleChannel(new ResourceLocation("nestworld_integrity", "reports"), () -> VERSION,
                NetworkRegistry.acceptMissingOr(VERSION), NetworkRegistry.acceptMissingOr(VERSION));
        timeline = NetworkRegistry.newSimpleChannel(new ResourceLocation("nestworld_integrity", "timeline"), () -> VERSION,
                NetworkRegistry.acceptMissingOr(VERSION), NetworkRegistry.acceptMissingOr(VERSION));
        freezes = NetworkRegistry.newSimpleChannel(new ResourceLocation("nestworld_integrity", "freezes"), () -> VERSION,
                NetworkRegistry.acceptMissingOr(VERSION), NetworkRegistry.acceptMissingOr(VERSION));

        reports.messageBuilder(Submission.class, 0, NetworkDirection.PLAY_TO_SERVER)
                .encoder((m, out) -> {
                    out.writeUUID(m.attempt()); out.writeUUID(m.reportId()); out.writeUtf(m.category(), 24);
                    out.writeUtf(m.title(), 160); out.writeUtf(m.steps(), 4000); out.writeUtf(m.expected(), 4000); out.writeUtf(m.actual(), 4000);
                })
                .decoder(in -> new Submission(in.readUUID(), in.readUUID(), in.readUtf(24), in.readUtf(160),
                        in.readUtf(4000), in.readUtf(4000), in.readUtf(4000)))
                .consumerMainThread((m, ctx) -> guarded(() -> receive(m, ctx.get()))).add();
        reports.messageBuilder(Receipt.class, 1, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((m, out) -> { out.writeUUID(m.attempt()); out.writeBoolean(m.accepted()); out.writeUtf(m.number(), 64); out.writeUtf(m.message(), 240); })
                .decoder(in -> new Receipt(in.readUUID(), in.readBoolean(), in.readUtf(64), in.readUtf(240)))
                .consumerMainThread((m, ctx) -> {}).add();

        timeline.messageBuilder(Attachment.class, 0, NetworkDirection.PLAY_TO_SERVER)
                .encoder((m, out) -> { out.writeUUID(m.attempt()); out.writeByteArray(m.compressed()); })
                .decoder(in -> new Attachment(in.readUUID(), in.readByteArray(MAX_TIMELINE)))
                .consumerMainThread((m, ctx) -> guarded(() -> stage(STAGED_TIMELINE, ctx.get(), m.attempt(), m.compressed()))).add();
        timeline.messageBuilder(Probe.class, 1, NetworkDirection.PLAY_TO_SERVER)
                .encoder((m, out) -> out.writeUUID(m.id()))
                .decoder(in -> new Probe(in.readUUID()))
                .consumerMainThread((m, ctx) -> guarded(() -> probe(m, ctx.get()))).add();
        timeline.messageBuilder(Clock.class, 2, NetworkDirection.PLAY_TO_CLIENT)
                .encoder(IntegrityReportChannels::writeClock)
                .decoder(in -> new Clock(in.readUUID(), in.readUUID(), in.readLong(), in.readLong(), in.readLong()))
                .consumerMainThread((m, ctx) -> {}).add();
        timeline.messageBuilder(Grant.class, 3, NetworkDirection.PLAY_TO_CLIENT)
                .encoder((m, out) -> { out.writeUUID(m.attempt()); out.writeUUID(m.player()); out.writeUtf(m.token(), 64); })
                .decoder(in -> new Grant(in.readUUID(), in.readUUID(), in.readUtf(64)))
                .consumerMainThread((m, ctx) -> {}).add();

        freezes.messageBuilder(Freezes.class, 0, NetworkDirection.PLAY_TO_SERVER)
                .encoder((m, out) -> { out.writeUUID(m.attempt()); out.writeByteArray(m.compressed()); })
                .decoder(in -> new Freezes(in.readUUID(), in.readByteArray(MAX_FREEZES)))
                .consumerMainThread((m, ctx) -> guarded(() -> stage(STAGED_FREEZES, ctx.get(), m.attempt(), m.compressed()))).add();
    }

    private static void writeClock(Clock m, FriendlyByteBuf out) {
        out.writeUUID(m.probe()); out.writeUUID(m.boot()); out.writeLong(m.tick()); out.writeLong(m.received()); out.writeLong(m.sent());
    }

    private static void guarded(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException ignored) {
            // a malformed or unexpected packet never reaches game code
        }
    }

    private static void stage(LinkedHashMap<Connection, Staged> map, NetworkEvent.Context ctx, UUID attempt, byte[] bytes) {
        if (ctx.getSender() == null) return;
        long now = System.nanoTime();
        map.values().removeIf(item -> now - item.received() >= STAGE_NS);
        Connection connection = ctx.getNetworkManager();
        if (map.containsKey(connection) || map.size() >= 64) return;
        map.put(connection, new Staged(attempt, bytes, now));
    }

    private static byte[] take(LinkedHashMap<Connection, Staged> map, Connection connection, UUID attempt) {
        Staged staged = map.remove(connection);
        return staged != null && System.nanoTime() - staged.received() < STAGE_NS && staged.attempt().equals(attempt) ? staged.bytes() : null;
    }

    private static void probe(Probe probe, NetworkEvent.Context ctx) {
        Subscription active = subscription;
        if (ctx.getSender() == null || active == null || !active.open) return;
        Connection connection = ctx.getNetworkManager();
        long now = System.nanoTime();
        Long previous = PROBES.get(connection);
        if (previous != null && now - previous < PROBE_NS) return;
        PROBES.put(connection, now);
        ReportClock answer;
        try {
            answer = active.clock.clock(probe.id());
        } catch (Throwable error) {
            fail(active, "playerReports:clock", error);
            return;
        }
        if (answer != null) timeline.sendTo(new Clock(probe.id(), answer.boot(), answer.tick(), answer.received(), answer.sent()),
                connection, NetworkDirection.PLAY_TO_CLIENT);
    }

    private static void receive(Submission m, NetworkEvent.Context ctx) {
        ServerPlayer player = ctx.getSender();
        if (player == null) return;
        Connection connection = ctx.getNetworkManager();
        byte[] clientTimeline = take(STAGED_TIMELINE, connection, m.attempt());
        byte[] clientFreezes = take(STAGED_FREEZES, connection, m.attempt());
        PlayerReportReply reply = new PlayerReportReply() {
            @Override public void receipt(boolean accepted, String number, String message) {
                if (!connection.isConnected()) return;
                reports.sendTo(new Receipt(m.attempt(), accepted, clip(number, 64), clip(message, 240)), connection, NetworkDirection.PLAY_TO_CLIENT);
            }
            @Override public void grant(String token) {
                if (token == null || !token.matches("[0-9a-f]{64}") || !connection.isConnected()
                        || !timeline.isRemotePresent(connection)) return;
                timeline.sendTo(new Grant(m.attempt(), player.getUUID(), token), connection, NetworkDirection.PLAY_TO_CLIENT);
            }
        };
        if (m.title().isBlank() || !CATEGORIES.contains(m.category())) {
            reply.receipt(false, "", "Перевір короткий опис і категорію звіту.");
            return;
        }
        Subscription active = subscription;
        if (active == null || !active.open) {
            reply.receipt(false, "", "Сервер зараз не приймає звіти. Звіт збережено на комп’ютері.");
            return;
        }
        PlayerReport report = new PlayerReport(player.getUUID(), player.getGameProfile().getName(), m.attempt(), m.reportId(),
                m.category(), m.title(), m.steps(), m.expected(), m.actual(), clientTimeline, clientFreezes,
                timeline.isRemotePresent(connection));
        try {
            active.sink.receive(report, reply);
        } catch (Throwable error) {
            fail(active, "playerReports:sink", error);
            reply.receipt(false, "", "Сервер не зберіг звіт. Спробуй пізніше.");
        }
    }

    private static void fail(Subscription active, String site, Throwable error) {
        active.close();
        active.failure.accept(site, error);
    }

    private static String clip(String value, int limit) {
        if (value == null) return "";
        return value.length() > limit ? value.substring(0, limit) : value;
    }
}
