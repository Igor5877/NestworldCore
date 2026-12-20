package net.nestworld.compat.ae2.glue;

import appeng.me.Grid;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.LongAdder;
import net.nestworld.compat.ae2.kernel.Ae2Kernel;

/**
 * 0.10.10 WORKER-GATE (fail-closed): ONE decision point before a grid's phase may go to the AE2 worker in model B or A —
 * before {@code ownedNow} / claims / any submission ({@link GridWorker#submit}, which every path uses: START / both END
 * phases, deferred craft calculations, held phases). Until 0.10.9 the worker took any grid that passed a deny-list,
 * whatever the addon's state. Now a grid goes to the worker only when ALL of:
 * <ol>
 * <li>{@code gridWorker} flag, addon active ({@link Ae2CompatMixinPlugin#isActive}), compatibility manifest ELIGIBLE,
 *     kernel mode NORMAL (DEGRADED / QUIESCING ⇒ everything on MAIN);</li>
 * <li>Core domain API present (submit / await / domain thread), synchronous MAIN service available, Core owner resolution
 *     available (bus transit / BE readiness never treat "unknown owner" as permission);</li>
 * <li>the mandatory mixins really applied ({@link MixinProof}: ingress guard, crafting ingress guard);</li>
 * <li>every machine class of the grid on the audited allow-list with its role's coverage active
 *     ({@link GridWorkerEligibility}).</li>
 * </ol>
 * Otherwise the phase runs inline on MAIN (the caller's existing fallback), and the grid's claims are released (an
 * admission lost at runtime never leaves a grid half on the worker; Core applies the release at the next barrier, where
 * the grid is demoted). The decision per grid (MAIN / B / A) and the first refusal reason are published in
 * {@code gridcensus worker}. Model B (worker, no claims) only with {@code allowModelB} (default true = the 0.10.9 B
 * profile under the new allow-list; {@code -Dnestworld.compatAe2.allowModelB=false} ⇒ a grid that is not A runs on MAIN).
 * Kill switch of the whole gate (0.10.9 behaviour): {@code -Dnestworld.compatAe2.workerGate=false}. MAIN only.
 */
public final class WorkerAdmission {
    private WorkerAdmission() {}

    public static final boolean GATE = !"false".equals(System.getProperty("nestworld.compatAe2.workerGate"));
    public static final boolean ALLOW_B = !"false".equals(System.getProperty("nestworld.compatAe2.allowModelB"));
    /** TEST-ONLY (rig): force one global refusal reason: manifest | mode | service | mixin | core. */
    static final String TEST_REFUSE = RigTools.property("testGateRefuse", "");

    /** see {@link AdmissionLogic.Verdict} */
    static final AdmissionLogic.Verdict MAIN = AdmissionLogic.Verdict.MAIN, B = AdmissionLogic.Verdict.B, A = AdmissionLogic.Verdict.A;

    /** decision CHANGES per (verdict: first refusal reason) — counted when a grid's decision changes, not per phase. */
    static final Map<String, LongAdder> REASONS = new ConcurrentHashMap<>();
    private static final Map<Grid, Object[]> DECISION = new WeakHashMap<>();   // MAIN only: {Verdict, reason}
    static final LongAdder checks = new LongAdder(), refusedGlobal = new LongAdder(), refusedGrid = new LongAdder(),
            refusedB = new LongAdder(), lostAdmission = new LongAdder(), submissionsAfterRefusal = new LongAdder();

    /** null ⇒ the addon / Core state allows worker execution at all. */
    static String globalRefusal() {
        if (!GridWorker.ENABLED) return "gridWorker flag off";
        if (!Ae2CompatMixinPlugin.isActive()) return "addon inactive (startup gate)";
        if (!Ae2Compat.manifestEligible || "manifest".equals(TEST_REFUSE)) return "compatibility manifest NOT ELIGIBLE (DEGRADED)";
        Ae2Kernel.Mode m = Ae2Compat.KERNEL.mode();
        if (m != Ae2Kernel.Mode.NORMAL || "mode".equals(TEST_REFUSE)) return "kernel mode " + m;
        if (!GridWorker.coreApi() || "core".equals(TEST_REFUSE)) return "Core ExecutionDomain API absent";
        if (!MainService.available() || "service".equals(TEST_REFUSE)) return "synchronous MAIN service unavailable";
        if (!BusTransit.ownerResolvable()) return "Core owner resolution unavailable";
        if (!MixinProof.APPLIED.containsKey("NetworkStorageGridMixin") || "mixin".equals(TEST_REFUSE)) return "ingress mixin NetworkStorageGridMixin not applied";
        if (GridWorker.CRAFT_GUARD && !MixinProof.APPLIED.containsKey("CraftIngressGuardMixin")) return "CraftIngressGuardMixin not applied";
        return null;
    }

    /** MAIN: null ⇒ this grid may go to the worker (B or A); otherwise the first refusal reason (⇒ MAIN). */
    static String refusal(Grid g) {
        checks.increment();
        if (!GATE) return GridWorkerEligibility.refusal(g);           // 0.10.9: eligibility only
        String why = globalRefusal();
        if (why != null) { refusedGlobal.increment(); return why; }
        why = GridWorkerEligibility.refusal(g);
        if (why != null) refusedGrid.increment();
        return why;
    }

    static void decided(Grid g, AdmissionLogic.Verdict v, String why) {
        Object[] cur = DECISION.get(g);
        if (cur != null && cur[0] == v && java.util.Objects.equals(cur[1], why)) return;   // unchanged: no bookkeeping per phase
        if (why != null) REASONS.computeIfAbsent(v + ": " + (why.length() > 140 ? why.substring(0, 140) : why), k -> new LongAdder()).increment();
        Object[] prev = DECISION.put(g, new Object[] { v, why });
        if (prev != null && prev[0] != MAIN && v == MAIN) lostAdmission.increment();
    }

    static String status() {
        int main = 0, b = 0, a = 0;
        for (Object[] d : DECISION.values()) switch ((AdmissionLogic.Verdict) d[0]) { case MAIN -> main++; case B -> b++; case A -> a++; }
        String g = globalRefusal();
        StringBuilder sb = new StringBuilder("workerGate{on=" + GATE + " allowModelB=" + ALLOW_B + " global=" + (g == null ? "OPEN" : "CLOSED: " + g)
                + " grids MAIN=" + main + " B=" + b + " A=" + a + " checks=" + checks.sum() + " refusedGlobal=" + refusedGlobal.sum()
                + " refusedGrid=" + refusedGrid.sum() + " refusedB=" + refusedB.sum() + " lostAdmission=" + lostAdmission.sum()
                + " submissionsAfterRefusal(must be 0)=" + submissionsAfterRefusal.sum() + (TEST_REFUSE.isEmpty() ? "" : " TEST testGateRefuse=" + TEST_REFUSE) + "}");
        REASONS.entrySet().stream().sorted((x, y) -> Long.compare(y.getValue().sum(), x.getValue().sum())).limit(10)
                .forEach(e -> sb.append("\n  ").append(e.getValue().sum()).append("× ").append(e.getKey()));
        return sb.append("\n").append(MixinProof.status()).toString();
    }

    /** Per grid: verdict + first refusal (for `gridcensus allowlist`). */
    static String decisionOf(Grid g) {
        Object[] d = DECISION.get(g);
        return d == null ? "-" : d[0] + (d[1] == null ? "" : " (" + d[1] + ")");
    }
}
