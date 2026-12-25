package net.nestworld.inspector.examples;

import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.network.Frames;
import net.nestworld.inspector.sdk.network.Nbt;

/**
 * TEST TOOLING (INS-03): queries the Core telemetry sections over a frame bridge and prints one line per answer
 * ({@code [dump] <sec> <view> -> <type> <code|keys> <bytes>}) plus the raw body (truncated) — evidence of the real
 * payload shapes and of permission answers.
 * usage: RigTelemetryDump &lt;bridgePort&gt; [section ...]   (no section = all telemetry sections)
 */
public final class RigTelemetryDump {
    public static void main(String[] args) throws Exception {
        RigV3Check.Bot b = new RigV3Check.Bot("dump", Integer.parseInt(args[0]));
        Thread.sleep(1500);
        Frames.Frame w = RigV3Check.hello(b);
        Map<String, Object> access = Nbt.compound(w.body(), "access");
        System.out.println("[dump] " + b.name + " " + w.type() + " profile=" + Nbt.str(access, "profile"));
        List<String> catalog = new java.util.ArrayList<>();
        for (Map<String, Object> s : Nbt.compounds(w.body(), "sections")) catalog.add(Nbt.str(s, "id"));
        System.out.println("[dump] catalog " + catalog);
        Object[][] qs = {
                {"core.server", RigV3Check.m()}, {"core.region", RigV3Check.m("size", 8)}, {"core.rounds", RigV3Check.m("windowS", 60)},
                {"core.threads", RigV3Check.m()}, {"core.threads", RigV3Check.m()}, {"core.maindeps", RigV3Check.m()},
                {"core.maindeps", RigV3Check.m("view", "graph", "size", 8)}, {"core.machines", RigV3Check.m("by", "mod")},
                {"core.machines", RigV3Check.m("by", "mod")}, {"core.machines", RigV3Check.m("by", "type")},
                {"core.machines", RigV3Check.m("by", "region")}, {"core.machines", RigV3Check.m("by", "chunk", "size", 5)},
                {"core.machines", RigV3Check.m("by", "machine")}, {"core.block", RigV3Check.m()}, {"core.sleep", RigV3Check.m()},
                {"core.quarantine", RigV3Check.m()}, {"core.telemetry", RigV3Check.m("tier", 0, "max", 40)},
                {"core.telemetry", RigV3Check.m("tier", 1, "max", 10, "series", "mspt,tps,cpuProcessPct")},
                {"core.telemetry", RigV3Check.m("view", "events", "sinceMs", 0L, "max", 20)},
                {"core.diagnostics", RigV3Check.m()}, {"core.diagnostics", RigV3Check.m("view", "explain")},
                {"core.diagnostics", RigV3Check.m("view", "input")}, {"core.incidents", RigV3Check.m()}};
        java.util.Set<String> only = new java.util.HashSet<>(java.util.Arrays.asList(args).subList(1, args.length));
        for (Object[] q : qs) {
            String sec = (String) q[0];
            if (!only.isEmpty() && !only.contains(sec)) continue;
            @SuppressWarnings("unchecked") Map<String, Object> a = new java.util.LinkedHashMap<>((Map<String, Object>) q[1]);
            long b0 = b.bytes.get();
            Frames.Frame f = b.call("v3.q", RigV3Check.m("sec", sec, "a", a));
            String what = f.type().equals("v3.err") ? Nbt.str(f.body(), "code") + " " + Nbt.str(f.body(), "msg")
                    : new java.util.TreeSet<>(Nbt.compound(f.body(), "d").keySet()).toString();
            System.out.println("[dump] " + sec + " " + a + " -> " + f.type() + " " + (what.length() > 400 ? what.substring(0, 400) + "…" : what)
                    + " bytes=" + (b.bytes.get() - b0));
            String body = String.valueOf(f.body());
            int cap = "input".equals(a.get("view")) ? 400_000 : 6000;   // the diagnostics input is kept whole (recorded test fixture)
            System.out.println("[raw] " + sec + " " + (body.length() > cap ? body.substring(0, cap) + "…" : body));
            if (sec.equals("core.incidents") && !f.type().equals("v3.err")) {
                for (String k : Nbt.compound(f.body(), "d").keySet()) {
                    if (!k.startsWith("i:")) continue;
                    String id = k.substring(2);
                    for (String part : new String[] {"summary", "raw", "after"}) {
                        Frames.Frame p = b.call("v3.q", RigV3Check.m("sec", "core.incidents", "a", RigV3Check.m("id", id, "part", part)));
                        String pb = String.valueOf(p.body());
                        System.out.println("[incident] " + id + " " + part + " -> " + p.type() + " " + (pb.length() > 3000 ? pb.substring(0, 3000) + "…" : pb));
                    }
                }
            }
        }
        System.exit(0);
    }
}
