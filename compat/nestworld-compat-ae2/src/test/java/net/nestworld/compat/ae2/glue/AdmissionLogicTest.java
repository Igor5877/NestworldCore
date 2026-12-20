package net.nestworld.compat.ae2.glue;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** 0.10.10 WORKER-GATE / WORKER-ALLOWLIST / OWNERSHIP-VERIFY: the pure decision functions. */
class AdmissionLogicTest {
    private static final AdmissionLogic.Verdict MAIN = AdmissionLogic.Verdict.MAIN, B = AdmissionLogic.Verdict.B, A = AdmissionLogic.Verdict.A;

    @Test
    void everyGateInputFailsClosed() {
        assertEquals(A, AdmissionLogic.decide(true, true, true, true, true, true, true, true, true, true));
        assertEquals(B, AdmissionLogic.decide(true, true, true, true, true, true, true, true, false, true));
        assertEquals(MAIN, AdmissionLogic.decide(true, true, true, true, true, true, true, true, false, false), "B disabled ⇒ MAIN");
        // each of the eight required inputs alone sends the grid to MAIN, with ownership verified and B allowed
        for (int i = 0; i < 8; i++) {
            boolean[] in = { true, true, true, true, true, true, true, true };
            in[i] = false;
            assertEquals(MAIN, AdmissionLogic.decide(in[0], in[1], in[2], in[3], in[4], in[5], in[6], in[7], true, true), "input " + i);
        }
    }

    private static final Set<String> DENY = Set.of("FormationPlanePart");
    private static final Map<String, String> ROLES = Map.of(
            "appeng.parts.networking.GlassCablePart", "CABLE",
            "net.pedroksl.advanced_ae.common.entities.AdvCraftingBlockEntity", "ADV_CPU",
            "appeng.parts.automation.FormationPlanePart", "NO_TOUCH");

    @Test
    void allowlistIsExactAndFailClosed() {
        java.util.function.Function<String, String> active = r -> null;
        assertNull(AdmissionLogic.classVerdict("appeng.parts.networking.GlassCablePart", "GlassCablePart", DENY, ROLES, true, active));
        // unknown class ⇒ refused (0.10.9: allowed); same simple name in another package ⇒ refused (no package / subclass implication)
        assertNotNull(AdmissionLogic.classVerdict("com.example.MysteryMachine", "MysteryMachine", DENY, ROLES, true, active));
        assertNotNull(AdmissionLogic.classVerdict("com.example.GlassCablePart", "GlassCablePart", DENY, ROLES, true, active));
        // deny wins even over the allow-list
        assertTrue(AdmissionLogic.classVerdict("appeng.parts.automation.FormationPlanePart", "FormationPlanePart", DENY, ROLES, true, active).startsWith("denied"));
        // allow-list off (kill switch) = 0.10.9 deny-list behaviour
        assertNull(AdmissionLogic.classVerdict("com.example.MysteryMachine", "MysteryMachine", DENY, ROLES, false, active));
        // role coverage inactive ⇒ refused (AdvancedAE CPU without the applied MAIN-service mixins)
        java.util.function.Function<String, String> advOff = r -> r.equals("ADV_CPU") ? "AdvCraftingCpuMainServiceMixin not applied" : null;
        assertTrue(AdmissionLogic.classVerdict("net.pedroksl.advanced_ae.common.entities.AdvCraftingBlockEntity", "AdvCraftingBlockEntity",
                DENY, ROLES, true, advOff).contains("coverage inactive"));
        assertNull(AdmissionLogic.classVerdict("net.pedroksl.advanced_ae.common.entities.AdvCraftingBlockEntity", "AdvCraftingBlockEntity",
                DENY, ROLES, true, active));
    }

    @Test
    void gridVerdictReportsFirstUnknownClass() {
        List<String[]> grid = List.of(new String[] { "appeng.parts.networking.GlassCablePart", "GlassCablePart" },
                new String[] { "com.example.MysteryMachine", "MysteryMachine" });
        String why = AdmissionLogic.gridVerdict(grid, DENY, ROLES, true, r -> null);
        assertNotNull(why);
        assertTrue(why.contains("com.example.MysteryMachine"));
        // swapping the unknown node for an allowed one (same node count) flips the verdict: no stale permission / refusal
        List<String[]> swapped = List.of(new String[] { "appeng.parts.networking.GlassCablePart", "GlassCablePart" },
                new String[] { "appeng.parts.networking.GlassCablePart", "GlassCablePart" });
        assertNull(AdmissionLogic.gridVerdict(swapped, DENY, ROLES, true, r -> null));
    }

    @Test
    void promotionNeedsEveryPositionVerified() {
        assertNull(AdmissionLogic.verifyOwnership(10, i -> true, i -> true, i -> true));
        // 1 of 10 not owned (Core refused it) ⇒ no promotion
        String w = AdmissionLogic.verifyOwnership(10, i -> i != 3, i -> true, i -> true);
        assertNotNull(w);
        assertTrue(w.contains("9/10") && w.contains("notOwned=1"), w);
        // owned but unloaded / replaced block entity ⇒ no promotion
        assertTrue(AdmissionLogic.verifyOwnership(10, i -> true, i -> i != 0, i -> true).contains("notLoaded=1"));
        assertTrue(AdmissionLogic.verifyOwnership(10, i -> true, i -> true, i -> i != 9).contains("changed=1"));
        assertNull(AdmissionLogic.verifyOwnership(0, i -> false, i -> false, i -> false), "empty set: nothing to verify");
    }
}
