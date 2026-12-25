package net.nestworld.inspector.gui;

import java.io.File;
import java.io.IOException;
import java.util.Locale;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.demo.DemoScenario;
import net.nestworld.inspector.sdk.model.Profile;

/**
 * Draws pages into PNG files without starting the game: {@code Preview <folder> <tab> [scenario] [profile] [WxH] [scale] [locale] [steps]}.
 * A page is shown as it looks some seconds after it was opened. Steps: a text = press the first shown text that starts
 * with it, {@code !x,y} = press there, {@code ~x,y,x2,y2} = drag, {@code %x,y,-3} = wheel, {@code =text} = type, {@code ^DOWN} = a key,
 * {@code @x,y} = the mouse stands there.
 */
public class Preview {
    final TestHost host;
    final Hub hub;
    final DemoProvider demo;
    final int w, h;
    private double mx = -1, my = -1;

    Preview(String locale, DemoScenario s, Profile p, int w, int h) {
        host = new TestHost(locale);
        hub = new Hub(host);
        demo = new DemoProvider();
        demo.controls().scenario(s).profile(p);
        host.now = demo.controls().now();
        hub.openDemo(demo);
        this.w = w;
        this.h = h;
    }

    /** The panel on a "real" server. */
    Preview(TestHost host, int w, int h) {
        this.host = host;
        hub = new Hub(host);
        demo = null;
        this.w = w;
        this.h = h;
    }

    /** Lets time pass; a server with threads of its own needs real time. */
    void pass(long millis) {
        demo.controls().advance(millis);
        host.now += millis;
    }

    /** Lets time pass with the page open. */
    ImageCanvas run(int seconds, int scale) {
        for (int i = 0; i < seconds * 5; i++) {
            pass(200);
            frame(mx, my);
        }
        ImageCanvas c = new ImageCanvas(w, h, scale);
        host.give(c);
        hub.draw(c, w, h, mx, my);
        return c;
    }

    ImageCanvas frame(double x, double y) {
        ImageCanvas c = new ImageCanvas(w, h, 0);
        hub.draw(c, w, h, x, y);
        if (!c.balanced()) throw new AssertionError("clip left open");
        return c;
    }

    /** A press at this place, seen by the next frame. */
    void press(double x, double y) { drag(x, y, x, y, 0); }

    void drag(double x, double y, double x2, double y2, int frames) {
        hub.ui.mouseDown(x, y, 0);
        for (int k = 0; k <= frames; k++) frame(x + (x2 - x) * k / Math.max(1, frames), y + (y2 - y) * k / Math.max(1, frames));
        hub.ui.mouseUp(0);
        frame(x2, y2);
    }

    /** Presses the middle of the first shown text that starts with this. */
    boolean press(String text) {
        for (ImageCanvas.Text t : frame(-1, -1).texts) {
            float cx = t.x() + t.w() / 2, cy = t.y() + t.h() / 2;
            if (t.s().startsWith(text) && t.clip().contains(cx, cy)) { press(cx, cy); return true; }
        }
        return false;
    }

    void step(String s) {
        char kind = s.charAt(0);
        String[] n = "!~@%".indexOf(kind) >= 0 ? s.substring(1).split(",") : new String[0];
        double[] at = new double[n.length];
        for (int i = 0; i < n.length; i++) at[i] = Double.parseDouble(n[i]);
        mx = my = -1;
        switch (kind) {
            case '!' -> press(at[0], at[1]);
            case '~' -> drag(at[0], at[1], at[2], at[3], 10);
            case '%' -> { hub.ui.wheel(at[2]); frame(at[0], at[1]); }
            case '@' -> { mx = at[0]; my = at[1]; }
            case '=' -> { for (char ch : s.substring(1).toCharArray()) { hub.ui.type(ch); frame(-1, -1); } }
            case '^' -> {
                try {
                    hub.ui.keyDown(net.nestworld.inspector.gui.ui.Keys.class.getField(s.substring(1)).getInt(null), 0);
                } catch (ReflectiveOperationException e) { throw new IllegalArgumentException(s, e); }
                frame(-1, -1);
            }
            default -> { if (!press(s)) System.out.println("not found: " + s); }
        }
        run(2, 0);
    }

    /** @param f name, tab, scenario, profile, WxH, scale, locale, steps… */
    String picture(String folder, String[] f) throws IOException {
        hub.open(Tab.valueOf(f[1].toUpperCase(Locale.ROOT)));
        run(6, 0);
        for (int i = 7; i < f.length; i++) step(f[i]);
        ImageCanvas c = run(1, Integer.parseInt(f[5]));
        c.save(new File(folder, f[0] + ".png"));
        return f[0] + "  draws " + c.calls + (host.missing.isEmpty() ? "" : "  MISSING " + host.missing);
    }

    public static void main(String[] a) throws IOException {
        String[] b = {a[0], a[1], "NORMAL", "ADMINISTRATOR", "960x600", "2", "uk_ua"};
        String[] all = java.util.Arrays.copyOf(a, Math.max(a.length, b.length));
        for (int i = a.length; i < b.length; i++) all[i] = b[i];
        String[] size = all[4].split("x");
        all[0] = System.getProperty("as", String.join("-", all[1], all[2], all[3], all[4], all[6]).toLowerCase(Locale.ROOT));
        System.out.println(new Preview(all[6], DemoScenario.valueOf(all[2]), Profile.valueOf(all[3]), Integer.parseInt(size[0]), Integer.parseInt(size[1])).picture(a[0], all));
    }
}
