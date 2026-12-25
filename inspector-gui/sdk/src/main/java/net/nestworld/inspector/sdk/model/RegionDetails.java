package net.nestworld.inspector.sdk.model;

import java.util.List;
import java.util.Map;

/**
 * Details of one region. Sections the source does not serve are listed in {@code unavailable} with a reason instead of
 * being filled with zeros.
 *
 * @param summary       the summary row
 * @param mode          execution mode ("REGION", "FREE_RUNNING", "MAIN", "QUARANTINE", "SLEEP", "UNKNOWN")
 * @param executor      thread name, "" unknown
 * @param players       players in the region (visible to this user)
 * @param counters      named counters (Core core.region: roundsExecuted, notExecuted:&lt;category&gt;, tps, pacePct, msptAvg,
 *                      msptP95, tickDebt, fifoDepth, mailbox, mainWaitMsPerSec, slowestPerSec, …; see docs/TELEMETRY.md)
 * @param neighbours    neighbouring region ids
 * @param unavailable   section name → reason it is not served
 */
public record RegionDetails(RegionSummary summary, String mode, String executor, List<String> players,
                            Map<String, Measure> counters, List<Integer> neighbours, Map<String, String> unavailable) {
    public RegionDetails {
        players = List.copyOf(players);
        counters = Map.copyOf(counters);
        neighbours = List.copyOf(neighbours);
        unavailable = Map.copyOf(unavailable);
    }
}
