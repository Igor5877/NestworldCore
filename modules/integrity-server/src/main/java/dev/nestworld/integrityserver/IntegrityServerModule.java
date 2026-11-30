package dev.nestworld.integrityserver;

import com.mojang.brigadier.arguments.IntegerArgumentType;
import com.mojang.brigadier.arguments.StringArgumentType;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.storage.LevelResource;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.server.ServerLifecycleHooks;
import net.nestworld.module.ModuleContext;
import net.nestworld.module.ModuleDescriptor;
import net.nestworld.module.ModuleId;
import net.nestworld.module.ModuleVersion;
import net.nestworld.module.NestWorldModule;
import net.nestworld.module.PlayerReport;
import net.nestworld.module.PlayerReportReply;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.UUID;

/**
 * NestWorld Integrity on the server, as a NestworldCore module (nestworld-modules/), replacing the former
 * Forge mod nestworld_integrity_server: server JFR and tick statistics, player reports with the server's own
 * snapshot, /nwdiag (status, profile, dump, journal) and the item journal. Network channels are Core's
 * (capability playerReports); this module adds nothing to gameplay.
 */
public final class IntegrityServerModule implements NestWorldModule {
    private static final Logger LOG = LoggerFactory.getLogger(IntegrityServerModule.class);
    private Diagnostics diagnostics;
    private JournalBuffer buffer;

    @Override public ModuleDescriptor descriptor() {
        return new ModuleDescriptor(new ModuleId("integrity-server"), new ModuleVersion("1.0.0"), "NestWorld Integrity Server");
    }

    @Override public void onEnable(ModuleContext context) {
        var server = ServerLifecycleHooks.getCurrentServer();
        if (server == null || !context.ownsServer(server)) throw new IllegalStateException("No owning server");
        var root = server.getWorldPath(LevelResource.ROOT).resolve("nestworld-integrity");
        Diagnostics created = new Diagnostics(root, CoreTelemetry.detect(server));
        diagnostics = created;

        buffer = new JournalBuffer(JournalBuffer.DEFAULT_CAPACITY);
        ReportWriter writer = new ReportWriter(buffer);
        if (context.subscribeItemJournal(buffer::deliver, writer::export) != null) {
            created.journal = writer;
        } else {
            LOG.warn("Item journal unavailable; reports are saved without item-journal.jsonl and server-log.jsonl");
        }

        context.registerListener(TickEvent.ServerTickEvent.class, event -> {
            if (!context.ownsServer(event.getServer())) return;
            if (event.phase == TickEvent.Phase.START) created.tickStarted(System.nanoTime());
            else created.tickEnded(System.nanoTime());
        });

        if (context.registerPlayerReports(this::report, created::clock) == null)
            LOG.warn("Player report channels unavailable; in-game reports are refused by Core");

        context.registerCommandTree(Commands.literal("nwdiag")
                .requires(source -> source.hasPermission(2))
                .then(Commands.literal("status").executes(ctx -> {
                    ctx.getSource().sendSuccess(() -> Component.literal(created.status()), false);
                    return 1;
                }))
                .then(Commands.literal("profile")
                        .executes(ctx -> profile(ctx.getSource(), 15))
                        .then(Commands.argument("seconds", IntegerArgumentType.integer(5, 30))
                                .executes(ctx -> profile(ctx.getSource(), IntegerArgumentType.getInteger(ctx, "seconds")))))
                .then(Commands.literal("journal").then(Commands.argument("player", StringArgumentType.word())
                        .executes(ctx -> journal(ctx.getSource(), StringArgumentType.getString(ctx, "player")))))
                .then(Commands.literal("dump").executes(ctx -> {
                    var source = ctx.getSource();
                    if (!created.dump("manual", message -> reply(source, message))) {
                        source.sendFailure(Component.literal("Знімок уже готується або діагностика ще запускається."));
                        return 0;
                    }
                    source.sendSuccess(() -> Component.literal("Знімок сервера готується у фоні."), false);
                    return 1;
                })));
        LOG.info("NestWorld Integrity server module enabled (reports, diagnostics, item journal)");
    }

    /** Server thread; the snapshot and files are written on the diagnostics worker. */
    private void report(PlayerReport report, PlayerReportReply reply) {
        Diagnostics active = diagnostics;
        if (active == null || !active.submit(report, reply))
            reply.receipt(false, "", "Сервер зараз готує інший знімок. Спробуй ще раз.");
    }

    private int profile(CommandSourceStack source, int seconds) {
        if (diagnostics == null || !diagnostics.profile(seconds, message -> reply(source, message))) {
            source.sendFailure(Component.literal("Профіль уже записується або діагностика ще запускається."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Профіль тіків готується. Вікно запису: " + seconds + " с."), false);
        return 1;
    }

    private int journal(CommandSourceStack source, String target) {
        var online = source.getServer().getPlayerList().getPlayerByName(target);
        UUID player;
        String label;
        if (online != null) {
            player = online.getUUID();
            label = online.getScoreboardName();
        } else {
            try {
                player = UUID.fromString(target);
                label = player.toString();
            } catch (IllegalArgumentException invalid) {
                source.sendFailure(Component.literal("Вкажи нік гравця онлайн або UUID."));
                return 0;
            }
        }
        if (diagnostics == null || !diagnostics.exportJournal(player, label.replaceAll("[^A-Za-z0-9_-]", "_"), message -> reply(source, message))) {
            source.sendFailure(Component.literal("Журнал недоступний або вже йде інший запис."));
            return 0;
        }
        source.sendSuccess(() -> Component.literal("Журнал гравця готується у фоні."), false);
        return 1;
    }

    private static void reply(CommandSourceStack source, String message) {
        source.getServer().execute(() -> source.sendSuccess(() -> Component.literal(message), false));
    }

    @Override public void onDisable() {
        if (diagnostics != null) diagnostics.close();
        diagnostics = null;
        if (buffer != null) buffer.clear();
        buffer = null;
    }
}
