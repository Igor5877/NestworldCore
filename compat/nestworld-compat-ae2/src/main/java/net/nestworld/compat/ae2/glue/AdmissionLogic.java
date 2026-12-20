package net.nestworld.compat.ae2.glue;

import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * 0.10.10 WORKER-GATE / WORKER-ALLOWLIST: the pure decision functions (no Minecraft / AE2 types; unit-tested in
 * {@code AdmissionLogicTest}). {@link WorkerAdmission} and {@link GridWorkerEligibility} feed them the live state.
 */
public final class AdmissionLogic {
    private AdmissionLogic() {}

    public enum Verdict { MAIN, B, A }

    /** MAIN unless every input allows the worker; A only for a grid whose ownership is verified; else B only if allowed. */
    public static Verdict decide(boolean flag, boolean active, boolean manifest, boolean normal, boolean coreApi, boolean service,
                                 boolean mixins, boolean gridEligible, boolean ownershipVerified, boolean allowB) {
        if (!(flag && active && manifest && normal && coreApi && service && mixins && gridEligible)) return Verdict.MAIN;
        if (ownershipVerified) return Verdict.A;
        return allowB ? Verdict.B : Verdict.MAIN;
    }

    /**
     * One machine class: null ⇒ may run on the worker. Deny (simple name) wins; then EXACT full-name allow-list (no
     * subclass / package implication); then the role's coverage must be active ({@code coverage.apply(role)} == null).
     */
    public static String classVerdict(String fullName, String simpleName, Set<String> denySimple, Map<String, String> allowedRoles,
                                      boolean allowlistOn, Function<String, String> coverage) {
        if (denySimple.contains(simpleName)) return "denied class " + fullName;
        if (!allowlistOn) return null;
        String role = allowedRoles.get(fullName);
        if (role == null) return "class not on the audited allow-list: " + fullName;
        String cov = coverage.apply(role);
        return cov == null ? null : "coverage inactive for " + fullName + ": " + cov;
    }

    /** First refusal over a grid's machine classes (iteration order of the grid), null ⇒ eligible. */
    public static String gridVerdict(Iterable<String[]> classes, Set<String> denySimple, Map<String, String> allowedRoles,
                                     boolean allowlistOn, Function<String, String> coverage) {
        for (String[] c : classes) {
            String w = classVerdict(c[0], c[1], denySimple, allowedRoles, allowlistOn, coverage);
            if (w != null) return w;
        }
        return null;
    }

    /**
     * 3.3 promotion check: every claimed position must be owned by the domain in the published snapshot, loaded, and hold
     * a block entity of the claimed type and the recorded identity. Returns null ⇒ promote; else the first failure.
     * {@code owns / loaded / sameBe} are evaluated per index.
     */
    public static String verifyOwnership(int n, java.util.function.IntPredicate owns, java.util.function.IntPredicate loaded,
                                         java.util.function.IntPredicate sameBe) {
        int notOwned = 0, notLoaded = 0, changed = 0, first = -1;
        for (int i = 0; i < n; i++) {
            boolean ok = true;
            if (!owns.test(i)) { notOwned++; ok = false; }
            else if (!loaded.test(i)) { notLoaded++; ok = false; }
            else if (!sameBe.test(i)) { changed++; ok = false; }
            if (!ok && first < 0) first = i;
        }
        if (notOwned + notLoaded + changed == 0) return null;
        return "partial ownership: " + (n - notOwned - notLoaded - changed) + "/" + n + " verified (notOwned=" + notOwned
                + " notLoaded=" + notLoaded + " changed=" + changed + " first index " + first + ")";
    }
}
