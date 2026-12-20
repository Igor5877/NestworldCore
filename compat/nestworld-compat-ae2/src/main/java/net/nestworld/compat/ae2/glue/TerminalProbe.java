package net.nestworld.compat.ae2.glue;

import appeng.api.networking.IGridNode;
import appeng.api.storage.ITerminalHost;
import appeng.me.Grid;
import appeng.menu.me.common.MEStorageMenu;
import java.util.ArrayList;
import java.util.UUID;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.server.MinecraftServer;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;

/**
 * AE2-CUBEWARPER-PERF-001 TEST-ONLY probe (rig flag {@code testTerminalProbe=N}): from server tick 400 on, N real AE2
 * {@code MEStorageMenu}s (the ME terminal menu) are open on the terminal parts of the largest grid for a fake player, and
 * every tick, at the start of the overworld's level tick (where a real player's menu broadcasts, before the level's AE2
 * END phases), each menu's {@code broadcastChanges()} runs on MAIN — the full server-side work of an open terminal
 * (network listing, craftables, diff, packets to the fake player's no-op connection). MAIN time inside the broadcasts is
 * measured.
 */
public final class TerminalProbe {
    private TerminalProbe() {}
    static final int N = RigTools.integer("testTerminalProbe", 0);
    static final LongAdder broadcasts = new LongAdder(), nanos = new LongAdder(), failures = new LongAdder();
    static volatile String last = "-", hosts = "-";
    private static final ArrayList<MEStorageMenu> MENUS = new ArrayList<>();
    private static FakePlayer fake;

    public static boolean on() { return N > 0; }

    /** MAIN, overworld level tick START. */
    public static void tick(MinecraftServer server) {
        if (N <= 0 || server.getTickCount() < 400) return;
        if (MENUS.isEmpty() && server.getTickCount() % 20 == 0) open(server);
        for (MEStorageMenu m : MENUS) {
            long t0 = System.nanoTime();
            try {
                m.broadcastChanges();
            } catch (Throwable t) {
                failures.increment();
                last = t.toString();
            }
            nanos.add(System.nanoTime() - t0);
            broadcasts.increment();
        }
    }

    private static void open(MinecraftServer server) {
        Grid best = null;
        for (Grid g : appeng.hooks.ticking.TickHandler.instance().getGridList())
            if (g.getPivot() != null && (best == null || g.size() > best.size())) best = g;
        if (best == null) return;
        if (fake == null) fake = FakePlayerFactory.get(server.overworld(),
                new com.mojang.authlib.GameProfile(UUID.fromString("6e9a1c2e-0000-4000-8000-00000000aeab"), "nw_termprobe"));
        ArrayList<String> found = new ArrayList<>();
        for (IGridNode node : best.getNodes()) {
            if (MENUS.size() >= N) break;
            if (node.getOwner() instanceof ITerminalHost host && node.getOwner() instanceof appeng.api.parts.IPart) {
                try {
                    MENUS.add(new MEStorageMenu(MEStorageMenu.TYPE, 1000 + MENUS.size(), fake.getInventory(), host));
                    found.add(host.getClass().getSimpleName());
                } catch (Throwable t) {
                    failures.increment();
                    last = t.toString();
                }
            }
        }
        hosts = "grid nodes=" + best.size() + " terminals=" + found;
    }

    public static String status() {
        long b = broadcasts.sum();
        return "terminalProbe{n=" + N + " menus=" + MENUS.size() + " " + hosts + " broadcasts=" + b + " usPerBroadcast="
                + (b == 0 ? "-" : nanos.sum() / b / 1000) + " failures(must be 0)=" + failures.sum() + " last=" + last + "}";
    }
}
