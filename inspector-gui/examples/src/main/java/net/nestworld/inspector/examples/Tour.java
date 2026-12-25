package net.nestworld.inspector.examples;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.commands.CommandForm;
import net.nestworld.inspector.sdk.commands.CommandPaths;
import net.nestworld.inspector.sdk.commands.CommandTree;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.demo.DemoScenario;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Subscription;

/**
 * Non-GUI tour of the SDK. The method {@link #tour} is the SAME code for every provider — only {@link #main}'s
 * provider construction differs:
 * <pre>
 *   ./gradlew :examples:run                                  → DemoProvider (local, invented data)
 *   ./gradlew :examples:run --args="bridge <host> <port>"  → NetworkProvider over a TCP frame bridge (tools/bridge)
 * </pre>
 * It reads data, switches the scenario, receives updates, closes the subscription and checks the access denial.
 * Exit code 0 = every check passed.
 */
public final class Tour {
    private Tour() {}

    /** What the tour may change in its source. Demo: controls; real server: an operator action (here via the bridge). */
    public interface Driver {
        void switchScenario(String label);

        void revokeAccess();

        /** Lets time pass (demo: advances the demo clock; real: sleeps). */
        void pass(long millis);
    }

    public static void main(String[] args) throws Exception {
        // the "client thread": one single thread, like the game's render thread
        Executor clientThread = Executors.newSingleThreadExecutor(r -> { Thread t = new Thread(r, "client-thread"); t.setDaemon(true); return t; });
        Inspector inspector;
        Driver driver;
        if (args.length >= 3 && args[0].equals("bridge")) {
            BridgeConnection bridge = BridgeConnection.connect(args[1], Integer.parseInt(args[2]));
            inspector = Inspector.create(bridge.provider(), clientThread);
            driver = bridge.driver();
        } else {
            DemoProvider demo = new DemoProvider();
            inspector = Inspector.create(demo, clientThread);
            driver = new Driver() {
                @Override public void switchScenario(String label) { demo.controls().scenario(DemoScenario.LOW_TPS); }
                @Override public void revokeAccess() { demo.controls().revoke(); }
                @Override public void pass(long millis) { demo.controls().advance(millis); sleep(50); }
            };
        }
        if (args.length >= 5 && args[3].equals("command")) {   // bridge only: preview + run one command as the player
            System.exit(runCommand(inspector, String.join(" ", java.util.Arrays.copyOfRange(args, 4, args.length))));
        }
        int failures = tour(inspector, driver);
        inspector.close();
        System.out.println(failures == 0 ? "[tour] RESULT PASS" : "[tour] RESULT FAIL (" + failures + ")");
        System.exit(failures == 0 ? 0 : 1);
    }

    /** Preview → confirmation → execute, printing the form of the command's path first. */
    static int runCommand(Inspector in, String line) {
        for (int i = 0; i < 100 && in.commands().getTree().join().availability() != Availability.AVAILABLE; i++) sleep(100);
        ActionPreview pv = in.commands().preview(line).join().value();
        System.out.println("[cmd] preview " + line + " → allowed=" + pv.allowed() + " risk=" + pv.risk() + " refusal=" + pv.refusal() + " effects=" + pv.effects());
        if (!pv.allowed()) return 1;
        Result<ActionResult> r = in.commands().execute(line, Confirmation.of(pv)).join();
        System.out.println("[cmd] execute → " + r.availability() + " " + (r.value() != null ? r.value().outcome() + " " + r.value().reason() : r.error()));
        sleep(1500);
        return r.availability() == Availability.AVAILABLE ? 0 : 1;
    }

    static void sleep(long ms) {
        try { Thread.sleep(ms); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    static int fails;

    static void check(boolean ok, String what) {
        System.out.println("[tour] " + (ok ? "ok   " : "FAIL ") + what);
        if (!ok) fails++;
    }

    /** The provider-independent part. Uses join() only because this is a console program — a GUI never blocks. */
    public static int tour(Inspector in, Driver driver) {
        fails = 0;
        for (int i = 0; i < 100 && in.connection().status() == ConnectionState.Status.CONNECTING || i < 1; i++) sleep(100);
        System.out.println("[tour] provider=" + in.info().kind() + " demo=" + in.isDemo() + " status=" + in.connection().status()
                + " server=" + in.info().serverVersion() + " protocol=" + in.info().protocol());

        // 1. read data
        AccessProfile me = in.access().getProfile().join().value();
        System.out.println("[tour] access: profile=" + me.profile() + " permissions=" + me.permissions().size() + " (" + me.derivation() + ")");
        Result<ServerOverview> ov = in.server().getOverview().join();
        check(ov.availability().hasValue(), "overview " + ov.availability());
        if (ov.availability().hasValue()) {
            ServerOverview o = ov.value();
            System.out.println("[tour] overview: tps=" + o.tps() + " mspt=" + o.msptMean() + " p95=" + o.msptP95() + " heapAfterGc=" + o.memory().heapAfterGc()
                    + " players=" + o.playerCount() + " health=" + o.health() + " alerts=" + o.alerts().size());
        }
        Result<Page<RegionSummary>> regs = in.regions().list(RegionQuery.all()).join();
        check(regs.availability().hasValue(), "regions " + regs.availability());
        if (regs.availability().hasValue()) {
            System.out.println("[tour] regions: total=" + regs.value().total());
            for (RegionSummary r : regs.value().items().subList(0, Math.min(3, regs.value().items().size()))) {
                System.out.println("[tour]   " + r.regionId() + " tick=" + r.tickMs() + " boundsChunks=" + r.chunkCount() + " health=" + r.health());
            }
        }
        Result<Page<MachineSummary>> types = in.machines().getTop(MachineQuery.topByCost(MachineSummary.Kind.TYPE, 3)).join();
        if (types.availability() == Availability.UNAVAILABLE && types.error().message().startsWith("warming")) {
            driver.pass(2500);
            types = in.machines().getTop(MachineQuery.topByCost(MachineSummary.Kind.TYPE, 3)).join();
        }
        System.out.println("[tour] machines by type: " + types.availability()
                + (types.availability().hasValue() ? " rows=" + types.value().items().size() : " reason=" + types.error().message()));
        Result<Page<MachineSummary>> individual = in.machines().getTop(MachineQuery.topByCost(MachineSummary.Kind.INDIVIDUAL, 3)).join();
        System.out.println("[tour] machines individually: " + individual.availability()
                + (individual.availability().hasValue() ? " total=" + individual.value().total() : " reason=" + individual.error().message()));
        Result<SettingsSnapshot> st = in.settings().list(null).join();
        System.out.println("[tour] settings: " + st.availability() + (st.availability().hasValue() ? " keys=" + st.value().settings().size()
                + " revision=" + st.value().revision() : ""));
        Result<List<Issue>> issues = in.diagnostics().getActiveIssues().join();
        System.out.println("[tour] active issues: " + issues.availability() + (issues.availability().hasValue() ? " n=" + issues.value().size() : ""));

        // commands from the synced tree (INS-021)
        Result<CommandTree> tree = in.commands().getTree().join();
        System.out.println("[tour] command tree: " + tree.availability() + (tree.availability().hasValue()
                ? " roots=" + tree.value().rootCommands().size() + " nestworld paths=" + CommandPaths.executablePaths(tree.value(), "nestworld", false).size()
                + " revision=" + tree.value().revision() : " reason=" + tree.error().message()));
        if (tree.availability().hasValue()) {
            Result<CommandForm> form = in.commands().describeForm(List.of("nestworld", "status")).join();
            if (form.availability().hasValue()) {
                System.out.println("[tour] form 'nestworld status': executable=" + form.value().executable() + " next=" + form.value().nextLiterals()
                        + " fields=" + form.value().nextFields().stream().map(f -> f.name() + ":" + f.kind() + "/" + f.fieldHint()).toList()
                        + " documented=" + form.value().documented());
            }
        }

        // 2. subscribe, 3. switch scenario, receive updates
        List<Result<ServerOverview>> updates = new CopyOnWriteArrayList<>();
        Subscription sub = in.server().subscribeOverview(updates::add);
        driver.pass(1500);
        driver.switchScenario("low tps");
        driver.pass(3000);
        check(updates.size() >= 2, "updates received: " + updates.size());
        if (!updates.isEmpty() && updates.get(updates.size() - 1).availability().hasValue()) {
            System.out.println("[tour] last update: tps=" + updates.get(updates.size() - 1).value().tps());
        }

        // 4. close the subscription: nothing arrives afterwards
        sub.close();
        int n = updates.size();
        driver.pass(3000);
        check(updates.size() == n, "no updates after close (" + (updates.size() - n) + ")");

        // 5. access denial: after the permission is revoked, staff data is refused by the source
        List<ConnectionState> sessions = new ArrayList<>();
        in.onSessionChange(sessions::add);
        driver.revokeAccess();
        for (int i = 0; i < 50 && sessions.isEmpty(); i++) driver.pass(200);
        Result<Page<RegionSummary>> denied = in.regions().list(RegionQuery.all()).join();
        check(denied.availability() == Availability.DENIED, "regions after revoke: " + denied.availability()
                + (denied.error() != null ? " (" + denied.error().code() + ")" : ""));
        AccessProfile after = in.access().getProfile().join().value();
        check(after.profile() == Profile.PLAYER, "profile after revoke: " + after.profile());
        return fails;
    }
}
