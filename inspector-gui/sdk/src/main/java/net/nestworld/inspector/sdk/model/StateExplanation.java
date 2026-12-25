package net.nestworld.inspector.sdk.model;

import java.util.List;

/**
 * "Explain the current state" (INS-012): every rule's verdict over the window, active findings first. Rules without data
 * are NO_DATA ("cause unknown"), never "healthy". Diagnostics change nothing. SDK 0.3.0.
 */
public record StateExplanation(Health level, String text, int activeFindings, int rules, int noDataRules, int windowSeconds, List<Issue> active,
                               List<Verdict> verdicts) {
    public StateExplanation {
        active = List.copyOf(active);
        verdicts = List.copyOf(verdicts);
    }

    /** {@code verdict}: MATCH, NORMAL or NO_DATA. */
    public record Verdict(String ruleId, String title, String component, String verdict, Health level, Issue.Confidence confidence, List<String> evidence) {
        public Verdict {
            evidence = List.copyOf(evidence);
        }
    }
}
