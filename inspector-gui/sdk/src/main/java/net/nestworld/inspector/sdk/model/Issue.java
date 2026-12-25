package net.nestworld.inspector.sdk.model;

import java.util.List;
import java.util.Map;

/**
 * A diagnostic finding (INS-012). Diagnostics never change anything.
 *
 * @param id          stable id of the rule instance
 * @param component   e.g. server, dimension:minecraft:overworld, region:3, mod:ae2
 * @param level       WARNING / CRITICAL (UNKNOWN when only lack of data)
 * @param measurements what was measured (name → value)
 * @param expected    expected range in words (e.g. "TPS ≥ 18")
 * @param evidence    facts that support it
 * @param confidence  CONFIRMED cause, SUSPECTED, CORRELATED, or NO_DATA ("cause unknown")
 * @param causes      possible causes (English; translation by id in the GUI)
 * @param advice      what to do
 * @param articles    knowledge article ids
 * @param actions     action ids that may help (each still needs its own permission)
 */
public record Issue(String id, long sinceMillis, String component, Health level, Map<String, Measure> measurements, String expected,
                    List<String> evidence, Confidence confidence, List<String> causes, List<String> advice, List<String> articles,
                    List<String> actions) {
    public enum Confidence { CONFIRMED, SUSPECTED, CORRELATED, NO_DATA }

    public Issue {
        measurements = Map.copyOf(measurements);
        evidence = List.copyOf(evidence);
        causes = List.copyOf(causes);
        advice = List.copyOf(advice);
        articles = List.copyOf(articles);
        actions = List.copyOf(actions);
    }
}
