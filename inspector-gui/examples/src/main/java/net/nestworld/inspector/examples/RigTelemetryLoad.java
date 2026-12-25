package net.nestworld.inspector.examples;

import java.util.Map;
import net.nestworld.inspector.sdk.network.Frames;
import net.nestworld.inspector.sdk.network.Nbt;

/**
 * TEST TOOLING (INS-018, INS-03 telemetry): one administrator Inspector client over a frame bridge subscribed to the
 * telemetry sections (8 streams = the per-session limit) for N seconds, plus a MAIN-DEPS query every 5 s; prints frames,
 * bytes and errors received.
 * With "map" as third argument: the streams of an open load map (two layers, 64 x 64 chunks around 0,0) and task manager
 * instead, plus an object query every 5 s.
 * With "public": what an ordinary player's screen subscribes to (core.public, core.metrics).
 * usage: RigTelemetryLoad &lt;bridgePort&gt; &lt;seconds&gt; [map | public]
 */
public final class RigTelemetryLoad {
    public static void main(String[] args) throws Exception {
        RigV3Check.Bot b = new RigV3Check.Bot("tload", Integer.parseInt(args[0]));
        int seconds = Integer.parseInt(args[1]);
        Thread.sleep(1500);
        Frames.Frame w = RigV3Check.hello(b);
        System.out.println("[tload] " + b.name + " " + w.type() + " profile=" + Nbt.str(Nbt.compound(w.body(), "access"), "profile"));
        Object[][] subs = {
                {"core.server", RigV3Check.m()}, {"core.region", RigV3Check.m("size", 64)}, {"core.threads", RigV3Check.m()},
                {"core.rounds", RigV3Check.m("windowS", 60)}, {"core.telemetry", RigV3Check.m("tier", 1, "max", 60)},
                {"core.diagnostics", RigV3Check.m("windowS", 60)}, {"core.incidents", RigV3Check.m()}, {"core.machines", RigV3Check.m("by", "mod")}};
        boolean map = args.length > 2 && args[2].equals("map");
        int[] area = {-512, -512, 511, 511};
        if (map) subs = new Object[][] {
                {"core.map", RigV3Check.m("dim", "minecraft:overworld", "layer", "DURATION", "zoom", 0, "area", area, "max", 4096)},
                {"core.map", RigV3Check.m("dim", "minecraft:overworld", "layer", "MACHINES", "zoom", 0, "area", area, "max", 4096)},
                {"core.region", RigV3Check.m("size", 256)}, {"core.threads", RigV3Check.m()}, {"core.maindeps", RigV3Check.m("view", "graph", "size", 256)}};
        boolean pub = args.length > 2 && args[2].equals("public");
        if (pub) subs = new Object[][] {{"core.public", RigV3Check.m()}, {"core.metrics", RigV3Check.m()}};
        for (Object[] s : subs) {
            Frames.Frame f = b.call("v3.sub", RigV3Check.m("sec", s[0], "a", s[1], "per", 1000L));
            System.out.println("[tload] sub " + s[0] + " -> " + f.type() + " " + (f.type().equals("v3.err") ? Nbt.str(f.body(), "code") : "sid=" + Nbt.i(f.body(), "sid", -1)));
        }
        long end = System.currentTimeMillis() + seconds * 1000L, nextQ = 0, bytes0 = b.bytes.get();
        long frames = 0;
        Map<String, Long> types = new java.util.TreeMap<>();
        while (System.currentTimeMillis() < end) {
            if (System.currentTimeMillis() >= nextQ) {
                nextQ = System.currentTimeMillis() + 5000;
                b.send("v3.q", pub ? RigV3Check.m("sec", "core.access", "a", RigV3Check.m()) : map ? RigV3Check.m("sec", "core.object", "a", RigV3Check.m("kind", "AT", "dim", "minecraft:overworld", "pos", new int[] {0, 64, 0}))
                        : RigV3Check.m("sec", "core.maindeps", "a", RigV3Check.m()));
            }
            Frames.Frame f = b.frames.poll(500, java.util.concurrent.TimeUnit.MILLISECONDS);
            if (f == null) continue;
            frames++;
            types.merge(f.type() + (f.type().equals("v3.err") ? ":" + Nbt.str(f.body(), "code") : ""), 1L, Long::sum);
        }
        System.out.println("[tload] " + b.name + " frames=" + frames + " bytes=" + (b.bytes.get() - bytes0) + " bytesPerSec="
                + (b.bytes.get() - bytes0) / Math.max(1, seconds) + " " + types);
        System.exit(0);
    }
}
