package net.nestworld.inspector.sdk.model;

import java.util.List;
import java.util.Map;

/**
 * MAIN-DEPS overview (INS-009, section {@code core.maindeps}, VIEW_ALL_MACHINES). SDK 0.3.0.
 *
 * @param sizeDistribution positions-per-group bucket ("1", "2-2", "3-4", "5-8", ...) → groups
 * @param independent      groups not coupled into a batch with another group
 * @param returnsToMain    stockReturns, submitRefusals, demotedGroups, releasedGroups, verifyFailures (cumulative)
 * @param returnReasons    group reason text → groups with that reason
 * @param cost             verifyCalls, dirtyMarks, mainAwaitMs, jobMs, phases, jobsRun
 * @param activeConflicts  concurrentWriters, foreignAccess (observed at run time; must be 0)
 * @param surveyRoutes     why block-entity ticks ran where they ran in the last survey (empty when none ran)
 * @param survey           "available" or the reason it is not
 */
public record MainDepsSummary(boolean hooks, boolean apply, boolean groupsActive, String policy, List<String> providers, int groups, int active,
                              int independent, Map<String, Integer> sizeDistribution, List<DependencyGraph.Node> largest, Measure groupTimeMs,
                              Map<String, Long> returnsToMain, Map<String, Integer> returnReasons, Map<String, Measure> cost,
                              Map<String, Long> activeConflicts, Map<String, Long> surveyRoutes, String survey) {
    public MainDepsSummary {
        providers = List.copyOf(providers);
        sizeDistribution = Map.copyOf(sizeDistribution);
        largest = List.copyOf(largest);
        returnsToMain = Map.copyOf(returnsToMain);
        returnReasons = Map.copyOf(returnReasons);
        cost = Map.copyOf(cost);
        activeConflicts = Map.copyOf(activeConflicts);
        surveyRoutes = Map.copyOf(surveyRoutes);
    }
}
