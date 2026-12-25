package net.nestworld.inspector.gui.logic;

import java.util.Map;
import java.util.regex.Pattern;
import net.nestworld.inspector.gui.ui.Say;

/**
 * The server and the SDK explain themselves in English sentences. Those that are always built the same way are said in
 * the player's language here, with the server's own numbers; every other one is shown as it came and marked as the
 * server's words, so nothing is guessed.
 */
public final class Said {
    private Said() {}

    /** "#" stands where the numbers are; "" is for what the panel says anyway in another place. */
    private static final Map<String, String> WHOLE = Map.ofEntries(
            Map.entry("DEMO: nothing is sent to any server", "said.demo"),
            Map.entry("demo: not executed on any server", "said.demo"),
            Map.entry("sent as the player through the normal game path; the server checks the player's rights", "said.player"),
            Map.entry("risk UNKNOWN (no documentation): review before running", ""),
            Map.entry("restart-only", ""),
            Map.entry("live: safe to change at runtime", ""),
            Map.entry("MSPT above the # ms budget for # s", "said.budget"),
            Map.entry("MSPT above # ms for # s (now # ms)", "said.budget.now"),
            Map.entry("MAIN has not ticked for # ms", "said.hang"),
            Map.entry("serial part # ms of # ms", "said.serial"),
            Map.entry("region ## tick # ms, the next slowest # ms", "said.region"),
            Map.entry("# queued mailbox items", "said.queue"),
            Map.entry("heap after GC # % of max", "said.heap"),
            Map.entry("# old GCs in # min", "said.gcs"),
            Map.entry("# tick errors in # s", "said.errors"),
            Map.entry("one group of # machines joined through a shared AE# network", "said.group"),
            Map.entry("last overview # min old", "said.old"),
            Map.entry("your team's furnace idles # % of the time", "said.furnace"),
            Map.entry("repeated rounds are measured only by the test probes", "said.probes"),
            Map.entry("mean MSPT within the # ms budget", "said.within"),
            Map.entry("longest tick of the second # ms", "said.longest"),
            Map.entry("longest tick # ms (demo)", "said.longest"),
            Map.entry("# collection(s)", "said.gc"),
            Map.entry("# collection(s), # old-generation", "said.gc.old"),
            Map.entry("bulk chunk generation capped", "said.generation"),
            Map.entry("the server stopped (normal stop, crash, kill or power loss) before the incident closed", "said.cut"),
            Map.entry("TPS ≥ #, MSPT ≤ # ms", "said.norm.tps"),
            Map.entry("region tick ≤ # ms", "said.norm.region"),
            Map.entry("heap after GC < # % of max", "said.norm.heap"),
            Map.entry("no repeated tick errors", "said.norm.errors"),
            Map.entry("largest group < #", "said.norm.group"),
            Map.entry("pushes every second", "said.norm.pushes"),
            Map.entry("restart-only (mixins at class load)", ""),
            Map.entry("documentation not provided by the developer — risk UNKNOWN: review before running", ""),
            Map.entry("sent as the player; the result is shown by the game (chat)", ""),
            Map.entry("demo: simulated", "said.demo"),
            Map.entry("Session pin of a mod namespace: its machines tick on MAIN until restart (thread choice only)", "said.pin.mod"),
            Map.entry("Runs the mod's machines on MAIN until restart (thread choice only)", "said.pin.mod"),
            Map.entry("Position pin: one machine ticks on MAIN until restart", "said.pin.one"),
            Map.entry("Runs one machine on MAIN until restart", "said.pin.one"),
            Map.entry("Splits a region in two (short pause of that region)", "said.split"),
            Map.entry("Re-checks that the quarantined machine is still there. Changes nothing.", "said.validate"),
            Map.entry("Lets the quarantined machine tick again after re-validation; skipped ticks are not replayed. Isolation level: one block-entity ticker.", "said.resume"),
            Map.entry("Writes one incident record off MAIN. No gameplay change.", "said.record"),
            Map.entry("threw # times within # s (threshold #)", "said.threw"),
            Map.entry("# tick errors", "said.failed"),
            Map.entry("IllegalStateException: demo failure", "said.failure"),
            Map.entry("block-entity-ticker: only the machine's own tick is not called", "said.ticker"),
            Map.entry("counted as events; wait time not measured separately", "said.events"),
            Map.entry("MAIN waited for the slowest region of each block-entity round", "said.wait.region"),
            Map.entry("MAIN waited for a full free-running region queue (no work dropped)", "said.wait.queue"),
            Map.entry("MAIN waited at the end of a keyed (MAIN-DEPS) phase", "said.wait.keyed"),
            Map.entry("JVM contention monitoring is off (demo)", "said.contention"),
            Map.entry("no due round (region asleep)", "said.asleep"),
            Map.entry("waiting for disk (demo)", "said.disk"),
            Map.entry("work stealing: region-# busy", "said.steal"),
            Map.entry("returned after round", "said.returned"),
            Map.entry("the logical-sleep layer is not part of this Core build (demo)", "said.nosleep"),
            Map.entry("the shadow layer does not publish per-machine sleep state", "said.shadow"),
            Map.entry("jar sha# mismatch: contract audited for another version (fail-closed)", "said.jar"),
            Map.entry("MAIN-DEPS groups run on MAIN/the keyed pool, not inside a region", "said.keyed"),
            Map.entry("block entities are not counted per region", "said.nocount"),
            Map.entry("not measured yet", "said.notyet"),
            Map.entry("# old-generation GCs in # min", "said.gcs"),
            Map.entry("Mekanism foreign-thread guard", "said.mekanism"),
            Map.entry("±# ms (demo)", "said.precision"),
            Map.entry("exact count (demo)", "said.exact"),
            Map.entry("server ray trace (demo)", ""),
            Map.entry("per-machine cost is not served yet (INS-#); use groupBy TYPE or MOD, or lookAt", "said.onlytypes"),
            Map.entry("per-machine cost is not served yet (INS-#, P#); use groupBy TYPE or MOD, or lookAt", "said.onlytypes"),
            Map.entry("a region/dimension is not an owner: per-machine data of a region needs VIEW_ALL_MACHINES", "said.owners"),
            Map.entry("not in a game", "said.nogame"),
            Map.entry("not connected to a server", "said.nogame"),
            Map.entry("no tree synced yet", "said.notree"),
            Map.entry("no command tree source", "said.notree"),
            Map.entry("the server re-checks permission (op #) on execute", "said.recheck"),
            Map.entry("no answer: the outcome on the server is UNKNOWN; retry with the SAME requestId", "said.outcome"),
            Map.entry("the Core has no register of mod networks; applied groups are in the view GROUPS", "said.nonetworks"),
            Map.entry("view permission lost", "said.lost"),
            Map.entry("no command tree synced yet", "said.notree"),
            Map.entry("no command tree source attached", "said.notree"));

    /** Sentences with a changing name inside: recognised by the part that stays. */
    private static final String[][] PART = {
            {"needs protocol v3", "said.newer"}, {"(protocol v2)", "said.newer"}, {"older than Inspector", "said.newer"}, {"not served", "said.later"},
            {"needs an OwnershipProvider", "why.ownership.more"}, {"no ownership provider on the server", "why.ownership.more"}, {"warming:", "said.warming"},
            {"with protocol v2)", "said.newer"}, {"does not offer section", "said.notoffered"}, {"stream ended (", "said.ended"}, {"no such object or not visible", "said.gone"}, {"demo setting ", "said.demo.setting"}};

    private static final Pattern NUMBER = Pattern.compile("\\d+(\\.\\d+)?");

    /** The sentence in the panel's words, the sentence itself when it is not known, "" when it need not be said. */
    public static String known(Say say, String english) {
        if (english == null) return "";
        if (english.startsWith("DEMO: ") && !WHOLE.containsKey(english)) return say.t("said.demo.begin", known(say, english.substring(6)));
        String s = english.startsWith("unavailable: ") ? english.substring(13) : english.startsWith("unknown: ") ? english.substring(9) : english;
        String key = WHOLE.get(NUMBER.matcher(s).replaceAll("#"));
        if (key != null) {
            if (key.isEmpty()) return "";
            return say.t(key, NUMBER.matcher(s).results().map(m -> say.uk() ? m.group().replace('.', ',') : m.group()).toArray());
        }
        for (String[] p : PART) if (s.contains(p[0])) return say.t(p[1]);
        return english;
    }

    /** The same, but foreign words are introduced as the server's. */
    public static String of(Say say, String english) {
        String s = known(say, english);
        return s.equals(english) && !s.isEmpty() ? say.t("why.said", s) : s;
    }
}
