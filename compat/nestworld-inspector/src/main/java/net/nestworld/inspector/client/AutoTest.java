package net.nestworld.inspector.client;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.nestworld.inspector.model.InspectorModel;
import net.nestworld.inspector.model.Views;

/**
 * Headless check driver, OFF unless {@code -Dnestworld.inspector.autotest=<dir>} is set (never in a normal game).
 * After joining a server it walks every tab and overlay mode, takes a screenshot of each and logs what the model
 * holds, optionally adds and removes a session pin ({@code -Dnestworld.inspector.autotest.pin=<namespace>}), then
 * quits the client. Lets the screens be checked on a host without a display (xvfb).
 */
@OnlyIn(Dist.CLIENT)
final class AutoTest {
    private AutoTest() {}

    static final String DIR = System.getProperty("nestworld.inspector.autotest");
    static final String PIN = System.getProperty("nestworld.inspector.autotest.pin", "");
    private static int step = -1;
    private static long stepStart, joinedAt;

    static void init() {
        if (DIR != null) log("autotest armed, dir " + DIR + (PIN.isEmpty() ? "" : ", pin " + PIN));
    }

    static void log(String s) {
        if (DIR == null) return;
        try {
            Files.createDirectories(Path.of(DIR));
            Files.writeString(Path.of(DIR, "autotest.log"), System.currentTimeMillis() + " " + s + System.lineSeparator(),
                    StandardCharsets.UTF_8, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
        } catch (IOException ignored) { }
    }

    private static void shot(Minecraft mc, String name) {
        try {
            Screenshot.grab(Path.of(DIR).toFile(), name + ".png", mc.getMainRenderTarget(), c -> log("screenshot " + name + ": " + c.getString()));
        } catch (Throwable t) {
            log("screenshot " + name + " failed: " + t);
        }
    }

    private static void next(long now) {
        step++;
        stepStart = now;
    }

    static void tick(Minecraft mc, long now) {
        if (DIR == null) return;
        InspectorModel m = ClientInspector.MODEL;
        if (mc.player == null) {
            joinedAt = 0;
            return;
        }
        if (joinedAt == 0) {
            joinedAt = now;
            step = -1;
            log("joined; state " + m.state());
        }
        long in = now - stepStart;
        int tabs = InspectorScreen.TABS.length;
        if (step == -1) {
            InspectorModel.State st = m.state();
            boolean terminal = st != InspectorModel.State.WAITING && st != InspectorModel.State.DISCONNECTED;
            if (terminal && now - joinedAt > 3000 || now - joinedAt > 30_000) {
                log("state " + st + " op=" + m.op() + " canWrite=" + m.canWrite() + " protocol=" + m.protocol() + " core=" + m.core());
                next(now);
            }
            return;
        }
        if (m.state() != InspectorModel.State.READY) {
            // show the state screen once, then quit
            if (step == 0) { mc.setScreen(new InspectorScreen()); next(now); return; }
            if (step == 1 && in > 2000) { shot(mc, "state-" + m.state().name().toLowerCase()); next(now); return; }
            if (step == 2 && in > 1500) { log("done"); mc.stop(); }
            return;
        }
        if (step < tabs * 2) {          // even step: select tab; odd step: wait, screenshot, log
            int t = step / 2;
            if (step % 2 == 0) {
                InspectorScreen.tab = t;
                InspectorScreen.tier = 0;
                mc.setScreen(new InspectorScreen());
                next(now);
            } else if (in > 5000) {
                shot(mc, "tab-" + InspectorScreen.TABS[t]);
                log("tab " + InspectorScreen.TABS[t] + ": " + summary(m));
                next(now);
            }
            return;
        }
        int s = step - tabs * 2;
        switch (s) {
            case 0 -> { mc.setScreen(null); ClientInspector.overlay = ClientInspector.Overlay.REGIONS; next(now); }
            case 1 -> { if (in > 4000) { shot(mc, "overlay-regions"); next(now); } }
            case 2 -> { ClientInspector.overlay = ClientInspector.Overlay.BLOCK_ENTITIES; next(now); }
            case 3 -> { if (in > 5000) { shot(mc, "overlay-block-entities"); log("near: " + (m.near() == null ? "none"
                    : m.near().bes().size() + " BEs, managed=" + m.near().managed())); next(now); } }
            case 4 -> {
                ClientInspector.overlay = ClientInspector.Overlay.OFF;
                if (PIN.isEmpty()) { step = 100; return; }
                log("pinSession add " + PIN + " sent=" + m.pinSession(PIN, true));
                next(now);
            }
            case 5 -> { if (in > 3000) { log("result: ok=" + m.lastResultOk() + " " + m.lastResult()); InspectorScreen.tab = 4;
                    mc.setScreen(new InspectorScreen()); next(now); } }
            case 6 -> { if (in > 4000) { shot(mc, "pins-after-add"); log("pins: " + pinsLine(m)); next(now); } }
            case 7 -> { log("pinSession remove " + PIN + " sent=" + m.pinSession(PIN, false)); next(now); }
            case 8 -> { if (in > 3000) { log("result: ok=" + m.lastResultOk() + " " + m.lastResult()); step = 100; } }
            default -> {
                if (step == 100) { log("done"); mc.setScreen(null); next(now); }
                else if (in > 1500) mc.stop();
            }
        }
    }

    private static String pinsLine(InspectorModel m) {
        Views.Pins p = m.pins();
        if (p == null) return "none";
        StringBuilder sb = new StringBuilder();
        for (Views.Pin x : p.mods()) sb.append(x.id()).append('[').append(x.origin()).append(x.inspectorOwned() ? ",inspector" : "").append("] ");
        return sb.toString();
    }

    private static String summary(InspectorModel m) {
        Views.Overview o = m.overview();
        StringBuilder sb = new StringBuilder();
        if (o != null) sb.append("tps=").append(o.tps()).append(" mspt=").append(o.mspt()).append(" players=").append(o.players().size())
                .append(" dims=").append(o.dims().size()).append(" alerts=").append(o.alerts().size());
        sb.append(" regionsDims=").append(m.regions().size());
        Views.History h = m.history(0);
        sb.append(" history0=").append(h == null ? -1 : h.get("tps").length);
        sb.append(" mods=").append(m.mods() == null ? "none" : m.mods().mainMods().size() + "/" + m.mods().hot().size());
        sb.append(" pins=").append(m.pins() == null ? "none" : m.pins().mods().size());
        sb.append(" spikes=").append(m.spikes() == null ? "none" : m.spikes().ticks().size());
        sb.append(" addons=").append(m.addons() == null ? "none" : m.addons().getCompound("sections").getAllKeys().size());
        sb.append(" domains=").append(m.domains().size());
        sb.append(" err=").append(m.lastError(System.currentTimeMillis()));
        return sb.toString();
    }
}
