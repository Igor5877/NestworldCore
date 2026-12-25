package net.nestworld.inspector.sdk.spi;

import java.util.List;
import java.util.Map;
import net.nestworld.inspector.sdk.commands.CommandForm;
import net.nestworld.inspector.sdk.commands.CommandTree;
import net.nestworld.inspector.sdk.model.AccessProfile;
import net.nestworld.inspector.sdk.model.ActionDescriptor;
import net.nestworld.inspector.sdk.model.ActionPreview;
import net.nestworld.inspector.sdk.model.ActionResult;
import net.nestworld.inspector.sdk.model.Article;
import net.nestworld.inspector.sdk.model.ArticleSummary;
import net.nestworld.inspector.sdk.model.BlockInspection;
import net.nestworld.inspector.sdk.model.CommandEntry;
import net.nestworld.inspector.sdk.model.Confirmation;
import net.nestworld.inspector.sdk.model.ImageRef;
import net.nestworld.inspector.sdk.model.Issue;
import net.nestworld.inspector.sdk.model.MachinePinState;
import net.nestworld.inspector.sdk.model.MachineQuery;
import net.nestworld.inspector.sdk.model.MachineSummary;
import net.nestworld.inspector.sdk.model.MetricHistory;
import net.nestworld.inspector.sdk.model.Page;
import net.nestworld.inspector.sdk.model.RegionDetails;
import net.nestworld.inspector.sdk.model.RegionId;
import net.nestworld.inspector.sdk.model.RegionQuery;
import net.nestworld.inspector.sdk.model.RegionSummary;
import net.nestworld.inspector.sdk.model.ServerOverview;
import net.nestworld.inspector.sdk.model.SettingChange;
import net.nestworld.inspector.sdk.model.SettingsResult;
import net.nestworld.inspector.sdk.model.SettingsSnapshot;
import net.nestworld.inspector.sdk.model.Suggestion;

/**
 * Everything a GUI can ask, as immutable values. Providers implement {@link InspectorProvider#request} by checking the
 * concrete type. Records have value equality, so a request is also its own cache key.
 *
 * @param <T> type of the result value
 */
public sealed interface Request<T> {
    /** Short stable name for logs and metrics (e.g. "server.overview"). */
    String name();

    record Overview() implements Request<ServerOverview> { public String name() { return "server.overview"; } }

    /** @param tier 0 = 1 s × 600, 1 = 10 s × 720, 2 = 60 s × 1440 */
    record History(int tier) implements Request<MetricHistory> { public String name() { return "server.history"; } }

    record Pins() implements Request<MachinePinState> { public String name() { return "machines.pins"; } }

    record RegionList(RegionQuery query) implements Request<Page<RegionSummary>> { public String name() { return "regions.list"; } }

    record RegionDetailsOf(RegionId id) implements Request<RegionDetails> { public String name() { return "regions.details"; } }

    record MachineTop(MachineQuery query) implements Request<Page<MachineSummary>> { public String name() { return "machines.top"; } }

    /**
     * Context query for the block under the crosshair. {@code dimension} null = let the source trace the view ray.
     */
    record LookAt(String dimension, int x, int y, int z, int maxDistance) implements Request<BlockInspection> {
        public String name() { return "machines.lookAt"; }
    }

    record Tree() implements Request<CommandTree> { public String name() { return "commands.tree"; } }

    record CommandSearch(String text, String locale, int limit) implements Request<List<CommandEntry>> {
        public String name() { return "commands.search"; }
    }

    /** @param input full command line without the leading slash; cursor = caret position */
    record Suggestions(String input, int cursor) implements Request<List<Suggestion>> { public String name() { return "commands.suggestions"; } }

    record Form(List<String> tokens) implements Request<CommandForm> {
        public Form {
            tokens = List.copyOf(tokens);
        }

        public String name() { return "commands.form"; }
    }

    /**
     * Runs a command line as the current player through the normal game path (never from the console). Commands of
     * UNKNOWN risk need a confirmation from {@link CommandPreview}.
     */
    record CommandRun(String commandLine, Confirmation confirmation) implements Request<ActionResult> {
        public String name() { return "commands.execute"; }
    }

    /** Validation without running: parses against the synced tree, returns a preview with risk and confirmation token. */
    record CommandPreview(String commandLine) implements Request<ActionPreview> { public String name() { return "commands.preview"; } }

    record Actions() implements Request<List<ActionDescriptor>> { public String name() { return "actions.list"; } }

    record ActionPreviewOf(String actionId, Map<String, String> parameters) implements Request<ActionPreview> {
        public ActionPreviewOf {
            parameters = Map.copyOf(parameters);
        }

        public String name() { return "actions.preview"; }
    }

    /** @param requestId idempotency key (1..64 chars [A-Za-z0-9_.:-]); a retry with the same id is not applied twice */
    record ActionRun(String actionId, Map<String, String> parameters, Confirmation confirmation, String requestId)
            implements Request<ActionResult> {
        public ActionRun {
            parameters = Map.copyOf(parameters);
        }

        public String name() { return "actions.execute"; }
    }

    /** @param section null = all sections */
    record SettingsList(String section) implements Request<SettingsSnapshot> { public String name() { return "settings.list"; } }

    /**
     * @param operation validate, apply or reset
     * @param scope     session or persistent
     */
    record SettingsWrite(String operation, String scope, long expectedRevision, List<SettingChange> changes, String requestId)
            implements Request<SettingsResult> {
        public SettingsWrite {
            changes = List.copyOf(changes);
        }

        public String name() { return "settings." + operation; }
    }

    record ArticleOf(String id, String locale) implements Request<Article> { public String name() { return "knowledge.article"; } }

    record ArticleSearch(String text, String locale) implements Request<List<ArticleSummary>> { public String name() { return "knowledge.search"; } }

    /** Knowledge categories with article counts visible to the user (since SDK 0.2.0). */
    record ArticleCategories(String locale) implements Request<List<net.nestworld.inspector.sdk.model.KnowledgeCategory>> {
        public String name() { return "knowledge.categories"; }
    }

    /** PNG bytes, validated (signature, declared size and dimensions, limits). */
    record Image(ImageRef ref) implements Request<byte[]> { public String name() { return "knowledge.image"; } }

    record ActiveIssues() implements Request<List<Issue>> { public String name() { return "diagnostics.active"; } }

    record Access() implements Request<AccessProfile> { public String name() { return "access.profile"; } }

    // ---- SDK 0.2.0 (protocol v3, INS-007/008/011): additive

    /** Metric registry with current values and evaluation (server-filtered by permission). */
    record Metrics() implements Request<List<net.nestworld.inspector.sdk.model.MetricInfo>> { public String name() { return "server.metrics"; } }

    /** SDK 0.4.0: TPS, MSPT, own ping, visible players — what the server owner lets players see. */
    record PublicStatusOf() implements Request<net.nestworld.inspector.sdk.model.PublicStatus> { public String name() { return "server.public"; } }

    /** Last applied settings changes, newest first. */
    record SettingsHistory(int max) implements Request<List<net.nestworld.inspector.sdk.model.SettingHistoryEntry>> {
        public String name() { return "settings.history"; }
    }

    /** Limits announced by the source. */
    record Limits() implements Request<net.nestworld.inspector.sdk.model.ProtocolLimits> { public String name() { return "server.limits"; } }

    /** Sections this user may read (v3 catalog). */
    record Sections() implements Request<List<net.nestworld.inspector.sdk.model.SectionInfo>> { public String name() { return "server.sections"; } }

    /**
     * Raw access to any server section by id (for sections newer than this SDK). Args: plain values (String, Number,
     * Boolean, Map, List). Subscribable when the section is.
     */
    record Section(String id, Map<String, Object> args) implements Request<net.nestworld.inspector.sdk.model.SectionData> {
        public Section {
            args = args == null ? Map.of() : Map.copyOf(args);
        }

        public String name() { return "section." + id; }
    }

    // ---- SDK 0.3.0 (INS-009/010/012/013/026, server telemetry sections): additive

    /** Server details: versions, tick percentiles (1 s / 10 s / 60 s), CPU, memory, GC, subsystems, queues, errors. */
    record ServerDetailsOf() implements Request<net.nestworld.inspector.sdk.model.ServerDetails> { public String name() { return "server.details"; } }

    /**
     * Executed / not executed work by reason.
     *
     * @param dimension null = all; @param region null = all regions; @param windowSeconds 1..120 for the window deltas
     */
    record Rounds(String dimension, Integer region, int windowSeconds) implements Request<net.nestworld.inspector.sdk.model.RoundsReport> {
        public String name() { return "server.rounds"; }
    }

    /** Threads, MAIN waits, execution domains (VIEW_EXECUTORS). */
    record Threads() implements Request<net.nestworld.inspector.sdk.model.ThreadsSnapshot> { public String name() { return "tasks.threads"; } }

    record MainDepsOverview() implements Request<net.nestworld.inspector.sdk.model.MainDepsSummary> { public String name() { return "maindeps.overview"; } }

    /** @param page 0-based, size 1..256 nodes per page */
    record MainDepsGraph(int page, int size) implements Request<net.nestworld.inspector.sdk.model.DependencyGraph> {
        public String name() { return "maindeps.graph"; }
    }

    record SleepState() implements Request<net.nestworld.inspector.sdk.model.SleepReport> { public String name() { return "machines.sleep"; } }

    record QuarantineState() implements Request<net.nestworld.inspector.sdk.model.QuarantineReport> { public String name() { return "machines.quarantine"; } }

    /**
     * Telemetry history. @param tier 0 = every tick (60 s, mspt only), 1 = 1 s × 300, 2 = 10 s × 360, 3 = 60 s × 1440 (tiers
     * 2/3 also return "&lt;series&gt;.max"); @param series empty = all; @param maxPoints 1..1440
     */
    record TelemetryHistory(int tier, List<String> series, int maxPoints) implements Request<net.nestworld.inspector.sdk.model.MetricHistory> {
        public TelemetryHistory {
            series = series == null ? List.of() : List.copyOf(series);
        }

        public String name() { return "server.telemetry"; }
    }

    /** Compares two intervals (epoch seconds, from ≤ to, each ≤ 24 h) of one series. */
    record HistoryCompare(String series, long aFrom, long aTo, long bFrom, long bTo) implements Request<net.nestworld.inspector.sdk.model.IntervalComparison> {
        public String name() { return "server.compare"; }
    }

    /** @param kind null = all kinds; @param max 1..512 newest events */
    record TelemetryEvents(long sinceMillis, String kind, int max) implements Request<List<net.nestworld.inspector.sdk.model.TelemetryEvent>> {
        public String name() { return "server.events"; }
    }

    /** "Explain the current state" over the last {@code windowSeconds} (10..300). */
    record ExplainState(int windowSeconds) implements Request<net.nestworld.inspector.sdk.model.StateExplanation> {
        public String name() { return "diagnostics.explain"; }
    }

    record Incidents() implements Request<net.nestworld.inspector.sdk.model.IncidentList> { public String name() { return "incidents.list"; } }

    /** @param part summary, triggers, before, after, rounds, machines, gcSaveGeneration, diagnostics, raw */
    record IncidentPartOf(String id, String part) implements Request<net.nestworld.inspector.sdk.model.IncidentPart> {
        public String name() { return "incidents.part"; }
    }

    /** Block context; {@code dimension} null = the server traces the player's view ray. */
    record BlockContextOf(String dimension, int x, int y, int z, int maxDistance) implements Request<net.nestworld.inspector.sdk.model.BlockContext> {
        public String name() { return "machines.block"; }
    }

    // ---- INS-024 / 025 / 034 (contracts in P0: DemoProvider serves them, the server answers UNAVAILABLE until P1)

    record MapArea(net.nestworld.inspector.sdk.world.MapQuery query) implements Request<net.nestworld.inspector.sdk.world.MapPage> {
        public String name() { return "map.area"; }
    }

    /** @param maxBlocks limit of listed blocks (1..4096); visible area optional (null = all allowed blocks) */
    record ObjectOf(net.nestworld.inspector.sdk.world.WorldObjectRef ref, int maxBlocks) implements Request<net.nestworld.inspector.sdk.world.WorldObject> {
        public String name() { return "objects.get"; }
    }

    record ObjectsAt(String dimension, int x, int y, int z) implements Request<List<net.nestworld.inspector.sdk.world.WorldObject>> {
        public String name() { return "objects.at"; }
    }

    record Executors() implements Request<List<net.nestworld.inspector.sdk.world.ExecutorInfo>> { public String name() { return "tasks.executors"; } }

    record Tasks(net.nestworld.inspector.sdk.world.TaskQuery query) implements Request<Page<net.nestworld.inspector.sdk.world.TaskInfo>> {
        public String name() { return "tasks.list"; }
    }
}
