package net.nestworld.inspector.sdk.network;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.model.*;

/**
 * Core protocol payloads (docs/contracts/InspectorProtocol.md + settings CONTRACT v2) → SDK snapshots. Lenient: a
 * missing number becomes {@link Measure#unknown}, never 0; unknown keys are ignored.
 */
final class NetworkMapping {
    private NetworkMapping() {}

    static Measure m(Map<String, Object> t, String k, String unit) {
        double v = Nbt.num(t, k);
        return Double.isNaN(v) ? Measure.unknown(unit) : Measure.of(v, unit);
    }

    static ServerOverview overview(Map<String, Object> t, boolean playerPositions) {
        Map<String, Object> kpi = Nbt.compound(t, "kpi");
        Map<String, Object> h = Nbt.compound(t, "heap");
        Measure tps = m(t, "tps", "tps"), mspt = m(t, "mspt", "ms");
        MemoryInfo mem = memory(h);
        int count = Nbt.i(t, "visiblePlayers", Integer.MIN_VALUE);          // players: visible ones, -1 unknown
        List<PlayerInfo> players = new ArrayList<>();
        for (Map<String, Object> p : Nbt.compounds(t, "players")) {
            int[] pos = Nbt.ints(p, "pos");
            boolean show = playerPositions && pos.length == 3;
            players.add(new PlayerInfo(Nbt.str(p, "name"), show ? Nbt.str(p, "dim") : null, show ? pos[0] : 0, show ? pos[1] : 0,
                    show ? pos[2] : 0, Nbt.i(p, "region", RegionSummary.NONE), -1));
        }
        List<DimensionInfo> dims = new ArrayList<>();
        for (Map<String, Object> d : Nbt.compounds(t, "dims")) {
            Map<String, Double> ph = new LinkedHashMap<>();
            Map<String, Object> pc = Nbt.compound(d, "phases");
            for (Map.Entry<String, Object> e : pc.entrySet()) if (e.getValue() instanceof Number n) ph.put(e.getKey(), n.doubleValue());
            Measure ms = m(d, "ms", "ms");
            dims.add(new DimensionInfo(Nbt.str(d, "id"), ms, Nbt.i(d, "players", -1), Nbt.i(d, "chunks", -1), Nbt.bool(d, "managed"),
                    Nbt.i(d, "regions", -1), Nbt.i(d, "freeRunning", -1), ph,
                    !ms.isKnown() ? Health.UNKNOWN : ms.value() > ServerOverview.TICK_BUDGET_MS ? Health.CRITICAL : ms.value() > 40 ? Health.WARNING : Health.NORMAL));
        }
        List<AlertInfo> alerts = alerts(Nbt.compounds(t, "alerts"));
        Health health = ServerOverview.tickHealth(tps, mspt).worst(mem.health());
        return new ServerOverview(Nbt.str(t, "core"), Nbt.l(t, "uptimeS", -1), tps, mspt, m(t, "msptMax", "ms"),
                m(t, "msptP50", "ms"), m(t, "msptP95", "ms"), m(t, "msptP99", "ms"),   // Core ≥ INS-009 (10 s window); unknown on older Cores
                m(kpi, "serialMs", "ms"), m(kpi, "parallelMs", "ms"), mem, count == Integer.MIN_VALUE ? players.size() : count, players, dims, alerts,
                Nbt.i(t, "longTicks10m", -1), health);
    }

    /** core.public (a Core before 2.1 sent the total instead of the visible players: that is not the asked number). */
    static net.nestworld.inspector.sdk.model.PublicStatus publicStatus(Map<String, Object> d) {
        Map<String, String> no = new java.util.TreeMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(d, "unavailable").entrySet()) no.put(e.getKey(), String.valueOf(e.getValue()));
        java.util.Set<String> off = new java.util.TreeSet<>(Nbt.strings(d, "off"));
        for (String k : List.of("tps", "mspt", "ping", "players")) if (!Nbt.has(d, k) && !off.contains(k)) no.putIfAbsent(k, "not sent by this server");
        return new net.nestworld.inspector.sdk.model.PublicStatus(m(d, "tps", "tps"), m(d, "mspt", "ms"), m(d, "ping", "ms"), m(d, "players", "count"), off, no);
    }

    static MemoryInfo memory(Map<String, Object> h) {
        Measure used = m(h, "usedMb", "MiB"), max = m(h, "maxMb", "MiB"), after = m(h, "afterGcMb", "MiB");
        Measure cu = m(h, "containerUsedMb", "MiB"), cl = m(h, "containerLimitMb", "MiB"), cin = m(h, "containerInactiveFileMb", "MiB");
        Health hh = Health.UNKNOWN;
        if (after.isKnown() && max.isKnown() && max.value() > 0) {
            double f = after.value() / max.value();
            hh = f > 0.85 ? Health.CRITICAL : f > 0.7 ? Health.WARNING : Health.NORMAL;
        }
        if (cu.isKnown() && cl.isKnown() && cl.value() > 0) {
            double f = (cu.value() - cin.orElse(0)) / cl.value();
            hh = hh.worst(f >= 0.95 ? Health.CRITICAL : f >= 0.9 ? Health.WARNING : Health.NORMAL);
        }
        return new MemoryInfo(used, m(h, "committedMb", "MiB"), max, after, Nbt.bool(h, "afterGcHeapOnly"), Nbt.l(h, "afterGcAgeMs", -1),
                m(h, "nonHeapUsedMb", "MiB"), m(h, "rssMb", "MiB"), cu, cl, cin, Nbt.l(h, "gcCount", -1), Nbt.l(h, "oldGcCount", -1),
                Nbt.l(h, "gcPauseMsTotal", -1), hh);
    }

    static List<AlertInfo> alerts(List<Map<String, Object>> l) {
        List<AlertInfo> out = new ArrayList<>();
        for (Map<String, Object> a : l) {
            String id = Nbt.str(a, "id");
            Health lvl = id.startsWith("containerPressure") || id.startsWith("lowTps") ? Health.CRITICAL : Health.WARNING;
            out.add(new AlertInfo(id, Nbt.str(a, "key"), Nbt.strings(a, "args"), Nbt.str(a, "text"), Nbt.l(a, "since", 0), Nbt.bool(a, "event"), lvl));
        }
        return out;
    }

    /** Alerts are rule hits on measured values: the symptom is measured, the cause is not known to the server. */
    static List<Issue> issues(List<AlertInfo> alerts) {
        List<Issue> out = new ArrayList<>();
        for (AlertInfo a : alerts) {
            Map<String, Measure> ms = new LinkedHashMap<>();
            for (int i = 0; i < a.args().size(); i++) {
                try {
                    ms.put("arg" + i, Measure.of(Double.parseDouble(a.args().get(i)), ""));
                } catch (NumberFormatException e) {
                    // non-numeric argument (e.g. a dimension id): kept in the evidence text only
                }
            }
            out.add(new Issue("alert:" + a.id(), a.sinceMillis(), a.id().contains(":") ? a.id().substring(a.id().indexOf(':') + 1) : "server",
                    a.level(), ms, "", List.of(a.text()), Issue.Confidence.NO_DATA, List.of("Cause unknown (the server reports the symptom only)"),
                    List.of(), List.of(), List.of()));
        }
        return out;
    }

    static List<RegionSummary> regions(Map<String, Object> t) {
        List<RegionSummary> out = new ArrayList<>();
        for (Map<String, Object> d : Nbt.compounds(t, "dims")) {
            String dim = Nbt.str(d, "id");
            for (Map<String, Object> r : Nbt.compounds(d, "regions")) {
                int[] b = Nbt.ints(r, "b");
                if (b.length < 4) continue;
                Measure ms = m(r, "ms", "ms");
                Health h = !ms.isKnown() ? Health.UNKNOWN : ms.value() > 40 ? Health.CRITICAL : ms.value() > 25 ? Health.WARNING : Health.NORMAL;
                out.add(new RegionSummary(Nbt.i(r, "id", RegionSummary.NONE), dim, b[0], b[1], b[2], b[3], ms, Nbt.bool(r, "fr"),
                        Nbt.i(r, "ents", -1), h));
            }
        }
        return out;
    }

    static MetricHistory history(Map<String, Object> t) {
        Map<String, double[]> m = new LinkedHashMap<>();
        Map<String, Object> s = Nbt.compound(t, "s");
        for (Map.Entry<String, Object> e : s.entrySet()) {
            if (!(e.getValue() instanceof int[] c)) continue;
            double[] v = new double[c.length];
            for (int i = 0; i < c.length; i++) v[i] = c[i] == Integer.MIN_VALUE ? Double.NaN : c[i] / 100.0;
            m.put(e.getKey(), v);
        }
        return new MetricHistory(Nbt.i(t, "tier", -1), Math.max(1, Nbt.i(t, "step", 1)), Nbt.l(t, "end", 0), m);
    }

    static MachinePinState pins(Map<String, Object> t) {
        return new MachinePinState(pinRows(t, "mods"), pinRows(t, "blockEntities"), pinRows(t, "entities"), Nbt.i(t, "positionPins", -1),
                Nbt.bool(t, "truncated"));
    }

    private static List<MachinePinState.Pin> pinRows(Map<String, Object> t, String k) {
        List<MachinePinState.Pin> out = new ArrayList<>();
        for (Map<String, Object> c : Nbt.compounds(t, k)) {
            out.add(new MachinePinState.Pin(Nbt.str(c, "id"), Nbt.str(c, "origin"), Nbt.str(c, "session"), Nbt.bool(c, "inspectorOwned"), Nbt.str(c, "auto")));
        }
        return out;
    }

    static BlockInspection lookAt(Map<String, Object> d) {
        int[] p = Nbt.ints(d, "pos");
        Map<String, Object> owner = Nbt.compound(d, "owner"), chunk = Nbt.compound(d, "chunk"), pins = Nbt.compound(d, "pins");
        List<String> pl = new ArrayList<>();
        for (Map.Entry<String, Object> e : pins.entrySet()) {
            if (e.getValue() instanceof String s && !s.isEmpty()) pl.add(e.getKey() + ":" + s);
            else if (e.getValue() instanceof Number n && n.intValue() != 0) pl.add(e.getKey());
        }
        boolean hit = Nbt.bool(d, "hit");
        String reasonName = Nbt.str(d, "reasonName");
        return new BlockInspection(hit, Nbt.str(d, "dim"), p.length > 0 ? p[0] : 0, p.length > 1 ? p[1] : 0, p.length > 2 ? p[2] : 0,
                Nbt.str(d, "block"), Nbt.has(d, "be") ? Nbt.str(d, "be") : null, owner.isEmpty() ? "UNKNOWN" : Nbt.str(owner, "kind"),
                Nbt.i(owner, "region", Nbt.i(chunk, "region", RegionSummary.NONE)), Nbt.str(owner, "thread"),
                reasonName.isEmpty() ? (hit ? "unknown" : "") : reasonName, Nbt.i(d, "group", 0), pl, hit ? null : Nbt.str(d, "reason"));
    }

    static SettingInfo setting(Map<String, Object> k) {
        Map<String, String> unav = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : Nbt.compound(k, "unavailable").entrySet()) unav.put(e.getKey(), String.valueOf(e.getValue()));
        return new SettingInfo(Nbt.str(k, "key"), Nbt.str(k, "provider"), Nbt.str(k, "section"), Nbt.str(k, "lang"), Nbt.str(k, "desc"),
                Nbt.str(k, "note"), Nbt.str(k, "type"), Nbt.has(k, "min") ? Nbt.str(k, "min") : null, Nbt.has(k, "max") ? Nbt.str(k, "max") : null,
                Nbt.strings(k, "enum"), Nbt.str(k, "value"), Nbt.str(k, "default"), Nbt.has(k, "pending") ? Nbt.str(k, "pending") : null,
                Nbt.str(k, "source"), Nbt.strings(k, "modes"), Nbt.bool(k, "live"), Nbt.bool(k, "restartOnly"), Nbt.bool(k, "readOnly"), unav,
                Nbt.l(k, "rev", -1), Nbt.strings(k, "dependsOn"), Nbt.str(k, "impact"), Nbt.strings(k, "risks"),
                Nbt.has(k, "unit") ? Nbt.str(k, "unit") : null, perm(Nbt.str(k, "perm")), incompat(Nbt.compounds(k, "incompatible")));
    }

    static Permission perm(String s) {
        if (s == null || s.isEmpty()) return null;
        try {
            return Permission.valueOf(s);
        } catch (IllegalArgumentException e) {
            return null;   // a newer server permission: unknown to this SDK
        }
    }

    private static List<String> incompat(List<Map<String, Object>> l) {
        List<String> out = new ArrayList<>();
        for (Map<String, Object> m : l) out.add(Nbt.str(m, "key") + "=" + Nbt.str(m, "value") + ": " + Nbt.str(m, "reason"));
        return out;
    }

    static SettingsSnapshot settings(Map<String, Object> d) {
        List<SettingInfo> l = new ArrayList<>();
        for (Map<String, Object> k : Nbt.compounds(d, "keys")) l.add(setting(k));
        Map<String, Object> store = Nbt.compound(d, "store");
        return new SettingsSnapshot(Nbt.l(d, "revision", -1), l, Nbt.bool(store, "available"), Nbt.has(store, "reason") ? Nbt.str(store, "reason") : null);
    }

    static SettingsResult settingsResult(Map<String, Object> b) {
        List<SettingsResult.Item> items = new ArrayList<>();
        for (Map<String, Object> r : Nbt.compounds(b, "results")) {
            items.add(new SettingsResult.Item(Nbt.str(r, "key"), Nbt.bool(r, "ok"), Nbt.has(r, "error") ? Nbt.str(r, "error") : null,
                    Nbt.has(r, "detail") ? Nbt.str(r, "detail") : null, Nbt.str(r, "old"), Nbt.has(r, "requested") ? Nbt.str(r, "requested") : null,
                    Nbt.str(r, "effective"), Nbt.has(r, "pending") ? Nbt.str(r, "pending") : null, Nbt.l(r, "rev", -1), Nbt.bool(r, "requiresRestart")));
        }
        return new SettingsResult(Nbt.str(b, "op"), Nbt.str(b, "scope"), Nbt.str(b, "requestId"), Nbt.bool(b, "ok"),
                Nbt.has(b, "error") ? Nbt.str(b, "error") : null, Nbt.has(b, "detail") ? Nbt.str(b, "detail") : null, Nbt.bool(b, "duplicate"),
                Nbt.l(b, "revision", -1), items);
    }

    static ErrorCode errorCode(String server) {
        return switch (server) {
            case "permission", "ownership_unknown" -> ErrorCode.PERMISSION;
            case "cost_exceeded", "too_many_subscriptions" -> ErrorCode.RATE_LIMITED;
            case "unknown_section", "unknown_op", "unknown_action", "unavailable" -> ErrorCode.NOT_SUPPORTED;
            case "invalid_argument" -> ErrorCode.INVALID_ARGUMENT;
            case "not_found" -> ErrorCode.NOT_FOUND;
            case "confirmation_required", "confirmation_invalid" -> ErrorCode.CONFIRMATION_REQUIRED;
            case "timeout" -> ErrorCode.TIMEOUT;
            case "cancelled" -> ErrorCode.CANCELLED;
            case "failed" -> ErrorCode.SERVER_ERROR;
            case "rate_limited" -> ErrorCode.RATE_LIMITED;
            case "unknown" -> ErrorCode.NOT_SUPPORTED;
            case "incompatible" -> ErrorCode.INCOMPATIBLE;
            case "malformed", "too_large" -> ErrorCode.MALFORMED;
            case "busy" -> ErrorCode.BUSY;
            case "conflict" -> ErrorCode.CONFLICT;
            case "too_many" -> ErrorCode.RATE_LIMITED;
            case "no_hello" -> ErrorCode.DISCONNECTED;
            default -> ErrorCode.SERVER_ERROR;
        };
    }
}
