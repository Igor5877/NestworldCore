package net.nestworld.inspector.examples;

import java.util.Map;
import net.nestworld.inspector.sdk.network.Frames;
import net.nestworld.inspector.sdk.network.Nbt;

/**
 * TEST TOOLING (INS-018 measurement): one "admin" Inspector client over a frame bridge that opens the typical GUI
 * streams (overview, players, regions, metrics, alerts at 1 s) and keeps them for N seconds; prints frames/bytes received.
 * usage: RigV3Load &lt;bridgePort&gt; &lt;seconds&gt;
 */
public final class RigV3Load {
    public static void main(String[] args) throws Exception {
        RigV3Check.Bot b = new RigV3Check.Bot("load", Integer.parseInt(args[0]));
        int seconds = Integer.parseInt(args[1]);
        Thread.sleep(1500);
        Frames.Frame w = RigV3Check.hello(b);
        System.out.println("[load] " + b.name + " " + w.type() + " profile=" + Nbt.str(Nbt.compound(w.body(), "access"), "profile"));
        for (String sec : new String[] {"core.overview", "core.players", "core.regions", "core.metrics", "core.alerts"}) {
            Frames.Frame f = b.call("v3.sub", RigV3Check.m("sec", sec, "a", RigV3Check.m(), "per", 1000L));
            System.out.println("[load] sub " + sec + " -> " + f.type() + " " + (f.type().equals("v3.err") ? Nbt.str(f.body(), "code") : "sid=" + Nbt.i(f.body(), "sid", -1)));
        }
        long end = System.currentTimeMillis() + seconds * 1000L;
        long frames = 0;
        Map<String, Long> types = new java.util.TreeMap<>();
        while (System.currentTimeMillis() < end) {
            Frames.Frame f = b.frames.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (f == null) continue;
            frames++;
            types.merge(f.type(), 1L, Long::sum);
        }
        System.out.println("[load] " + b.name + " frames=" + frames + " " + types);
        System.exit(0);
    }
}
