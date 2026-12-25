package net.nestworld.inspector.gui.pages;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.TreeSet;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Tab;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.gui.logic.Names;
import net.nestworld.inspector.gui.logic.Said;
import net.nestworld.inspector.gui.logic.Place;
import net.nestworld.inspector.gui.ui.Field;
import net.nestworld.inspector.gui.ui.Flow;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Num;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Scroll;
import net.nestworld.inspector.gui.ui.Table;
import net.nestworld.inspector.gui.ui.Table.Cell;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.model.DependencyGraph;
import net.nestworld.inspector.sdk.model.MainDepsSummary;
import net.nestworld.inspector.sdk.model.PageRequest;
import net.nestworld.inspector.sdk.model.Permission;
import net.nestworld.inspector.sdk.model.RegionId;
import net.nestworld.inspector.sdk.model.ThreadsSnapshot;
import net.nestworld.inspector.sdk.model.ThreadsSnapshot.ThreadSample;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.world.TaskInfo;
import net.nestworld.inspector.sdk.world.TaskQuery;
import net.nestworld.inspector.sdk.world.WorldObjectRef;

/** Which threads the server has, what runs on them, and which machines depend on each other. View only. */
public final class TasksPage extends ObjectView {
    private enum Part { THREADS, TASKS, MAINDEPS }

    private static final int NODES = 100;
    private Part part = Part.THREADS;
    private String group = "", threadId, taskId, nodeId;
    private TaskQuery.View kind = TaskQuery.View.TASKS;
    private final Field filter = new Field(64);
    private int graphPage;
    private long from, to;
    private final Scroll detail = new Scroll();

    public TasksPage(Hub hub) { super(hub); }

    @Override
    public void reset() {
        threadId = taskId = nodeId = null;
        graphPage = 0;
        group = "";
    }

    @Override
    public void show(Object target) {
        if (target instanceof TaskQuery q) { part = Part.TASKS; kind = q.view(); filter.set(q.filter() == null ? "" : q.filter()); taskId = null; }
        if ("maindeps".equals(target)) part = Part.MAINDEPS;
        if ("threads".equals(target)) part = Part.THREADS;
    }

    @Override
    public boolean back() {
        if (part == Part.THREADS && threadId != null) { threadId = null; return true; }
        if (part == Part.TASKS && taskId != null) { taskId = null; return true; }
        if (part == Part.MAINDEPS && nodeId != null) { nodeId = null; return true; }
        return false;
    }

    @Override
    public void draw(Rect r) {
        List<Part> l = new ArrayList<>(List.of(Part.THREADS, Part.TASKS));
        if (can(Permission.VIEW_ALL_MACHINES)) l.add(Part.MAINDEPS);
        if (!l.contains(part)) part = Part.THREADS;
        Flow f = Hub.controls(title(r, t("tab.tasks")));
        part = l.get(ui.tabs(f, l.stream().map(p -> t("tasks.part." + p.name().toLowerCase(Locale.ROOT))).toList(), l.indexOf(part)));
        Rect body = r.dropTop(f.bottom() - r.y() + 7);
        switch (part) {
            case THREADS -> threads(body);
            case TASKS -> tasks(body);
            case MAINDEPS -> mainDeps(body);
        }
    }

    // ------------------------------------------------------------------ threads

    private String state(String s) { return ui.say.or("thread." + s, s); }

    private final Table<ThreadSample> threads = new Table<ThreadSample>().by(ThreadSample::id).sorted("cpu", true)
            .text("tasks.col.thread", 90, 3, "name", s -> {
                boolean blocked = s.state().equals("BLOCKED_ON_MONITOR"), busy = s.state().equals("RUNNING") || s.state().equals("IO_OR_NATIVE");
                return Cell.of(Names.thread(s.name())).with(blocked ? Icon.WARN : busy ? Icon.OK : Icon.NONE, blocked ? Theme.AMBER : busy ? Theme.MINT : Theme.FAINT);
            })
            .textFrom(400, "tasks.col.state", 90, 2, null, s -> Cell.quiet(state(s.state())))
            .drawn(250, "tasks.col.recent", 70, 3, (ui, c, s) -> recent(c, s))
            .number("tasks.col.cpu", 40, "cpu", s -> Cell.of(num.measure(s.cpuPercent())))
            .number("tasks.col.queue", 40, 330, "queue", s -> Cell.quiet(num.count(s.fifoDepth())));

    /** How much of each short interval the thread computed; what it waited for is in the words beside it. */
    private void recent(Rect c, ThreadSample s) {
        int base = c.y() + c.h() - 3, high = c.h() - 5;
        ui.fill(c.x(), base, c.w(), 1, Theme.EDGE);
        long span = Math.max(1, to - from);
        for (ThreadsSnapshot.Interval i : s.intervals()) {
            int a = c.x() + (int) ((i.startMillis() - from) * c.w() / span), b = c.x() + (int) ((i.endMillis() - from) * c.w() / span);
            double share = i.cpuMs() / Math.max(1, i.endMillis() - i.startMillis());
            int h = (int) Math.round(Math.max(0, Math.min(1, share)) * high), w = Math.max(1, b - a - (b - a > 3 ? 1 : 0));
            boolean blocked = "BLOCKED_ON_MONITOR".equals(i.state());
            if (blocked) ui.fill(a, base - 1, w, 2, Theme.AMBER);
            ui.fill(a, base - h, w, h, blocked ? Theme.AMBER : Theme.DATA);
        }
        ui.tip(c, t("tasks.recent.tip", num.span((to - from) / 1000)));
    }

    private void threads(Rect r) {
        Live<ThreadsSnapshot> l = data().poll(new Request.Threads(), 2000);
        if (empty(r, l)) return;
        ThreadsSnapshot s = l.value();
        Flow f = new Flow(r.x(), r.y(), r.right(), Ui.BUTTON);
        List<String> groups = new ArrayList<>();
        groups.add("");
        groups.addAll(new TreeSet<>(s.groups().keySet()));
        if (!groups.contains(group)) group = "";
        String g = ui.select(f.take(150), t("tasks.group"), groups, group, k -> k.isEmpty() ? t("tasks.group.all") : groupName(k));
        if (!g.equals(group)) { group = g; threadId = null; threads.select(null); }
        List<ThreadSample> rows = new ArrayList<>();
        int busy = 0;
        from = Long.MAX_VALUE;
        to = 0;
        for (ThreadSample t : s.threads()) {
            if (!group.isEmpty() && !group.equals(t.group())) continue;
            rows.add(t);
            if (t.state().equals("RUNNING")) busy++;
            for (ThreadsSnapshot.Interval i : t.intervals()) { from = Math.min(from, i.startMillis()); to = Math.max(to, i.endMillis()); }
        }
        if (from > to) from = to;
        rows.sort((a, b) -> {
            int c = "name".equals(threads.sort()) ? a.name().compareToIgnoreCase(b.name())
                    : "queue".equals(threads.sort()) ? Integer.compare(a.fifoDepth(), b.fifoDepth())
                    : Double.compare(a.cpuPercent().orElse(-1), b.cpuPercent().orElse(-1));
            return c == 0 ? a.name().compareToIgnoreCase(b.name()) : threads.descending() ? -c : c;
        });
        ui.line(n("tasks.threads", rows.size(), num.whole(busy)), f.rest(60), Theme.FAINT);
        Rect body = r.dropTop(f.bottom() - r.y() + 6);
        Two t = two(body, threadId != null, 280);
        ThreadSample chosen = threads.shown(rows);
        if (t.list() != null) {
            ThreadSample hit = threads.draw(ui, t.list(), "threads", rows);
            if (hit != null) { threadId = hit.id(); chosen = hit; detail.to(0); }
            stale(t.list().top(12), l);
        }
        if (t.detail() != null && chosen != null) thread(backTo(t, this::back), s, chosen);
    }

    private String groupName(String g) { return ui.say.or("thread.group." + g, g); }

    private void thread(Rect r, ThreadsSnapshot s, ThreadSample k) {
        Rect in = ui.beginScroll(r, detail);
        int x = in.x(), y = in.y(), w = in.w();
        ui.line(Names.thread(k.name()), new Rect(x, y, w, 10), Theme.INK, 0, true);
        y += 14;
        y = pair(t("tasks.group.one"), groupName(k.group()), x, y, w);
        y = pair(t("object.state"), state(k.state()), k.state().equals("BLOCKED_ON_MONITOR") ? Theme.AMBER : Theme.INK, x, y, w);
        if (!k.lock().isEmpty()) y = pair(t("tasks.lock"), k.lock(), x, y, w);
        if (!k.lockOwner().isEmpty()) y = pair(t("tasks.lock.owner"), Names.thread(k.lockOwner()), Theme.AMBER, x, y, w);
        y = pair(t("tasks.cpu"), num.measure(k.cpuPercent()), x, y, w);
        ui.bar(new Rect(x, y - 1, w, 1), k.cpuPercent().orElse(Double.NaN) / 100, Theme.MUTED);
        y += 3;
        if (!k.cpuPercent().isKnown()) y += ui.para(t("tasks.warming"), x, y, w, Theme.FAINT) + 2;
        if (k.regionId() != Integer.MIN_VALUE) y = pair(t("object.region"), "#" + k.regionId(), x, y, w);
        if (k.fifoDepth() >= 0) y = pair(t("tasks.queue"), num.whole(k.fifoDepth()), x, y, w);
        if (k.tickDebt() > 0) y = pair(t("counter.tickDebt"), num.whole(k.tickDebt()) + " " + t("unit.ticks"), Theme.AMBER, x, y, w);
        for (ThreadsSnapshot.DomainInfo d : s.domains()) {
            if (!d.thread().equals(k.name())) continue;
            y = heading(t("tasks.domain", d.name()), x, y + 8, w);
            y = pair(t("tasks.domain.pending"), num.whole(d.pending()), x, y, w);
            y = pair(t("tasks.domain.jobs"), num.count(d.jobs()), x, y, w);
            y = pair(t("tasks.domain.failures"), num.whole(d.failures()), d.failures() > 0 ? Theme.AMBER : Theme.INK, x, y, w);
            y = pair(t("tasks.domain.refused"), num.whole(d.refused()), d.refused() > 0 ? Theme.AMBER : Theme.INK, x, y, w);
        }
        if (k.group().equals("MAIN")) y = waits(s, x, y + 8, w);
        ui.endScroll(y + 4);
    }

    /** What the main thread waited for, the longest wait first. */
    private int waits(ThreadsSnapshot s, int x, int y, int w) {
        for (String k : List.of("tickMs", "serialMs", "waitMs")) {
            ThreadsSnapshot.WaitInfo i = s.mainWaits().get("kpi." + k);
            if (i != null) y = pair(t("tasks.kpi." + k), num.ms(i.waitMsTotal()), x, y, w);
        }
        y = heading(t("tasks.waits"), x, y + 4, w);
        List<Map.Entry<String, ThreadsSnapshot.WaitInfo>> l = new ArrayList<>(new TreeMap<>(s.mainWaits()).entrySet());
        l.removeIf(e -> e.getKey().startsWith("kpi."));
        l.sort(java.util.Comparator.comparingDouble(e -> -e.getValue().waitMsPerSecond().orElse(-1)));
        for (Map.Entry<String, ThreadsSnapshot.WaitInfo> e : l) {
            ThreadsSnapshot.WaitInfo i = e.getValue();
            double per = i.waitMsPerSecond().orElse(Double.NaN);
            Rect line = new Rect(x, y - 1, w, 14);
            y = pair(ui.say.or("wait." + e.getKey(), e.getKey()), num.measure(i.waitMsPerSecond()), per >= 200 ? Theme.AMBER : Theme.INK, x, y, w);
            ui.bar(new Rect(x, y - 1, w, 1), per / 1000, per >= 200 ? Theme.AMBER : Theme.MUTED);
            y += 3;
            ui.tip(line, t("tasks.wait.tip", Said.known(ui.say, i.meaning()), num.measure(i.waitMsTotal())) + (i.timeouts() > 0 ? "\n" + t("tasks.wait.timeouts", num.whole(i.timeouts())) : ""));
        }
        if (l.isEmpty()) y += ui.para(t("why.unavailable"), x, y, w, Theme.FAINT);
        y += ui.para(t("tasks.waits.more"), x, y + 4, w, Theme.FAINT) + 4;
        for (Map.Entry<String, String> e : new TreeMap<>(s.notMeasured()).entrySet())
            y += ui.para(t("tasks.notmeasured", ui.say.or("wait." + e.getKey(), e.getKey()), Said.known(ui.say, e.getValue())), x, y + 4, w, Theme.FAINT) + 4;
        return y;
    }

    // ------------------------------------------------------------------ tasks

    private final Table<TaskInfo> tasks = new Table<TaskInfo>().by(k -> k.ref().id()).sorted(TaskQuery.Sort.DURATION, true)
            .text("tasks.col.task", 100, 4, TaskQuery.Sort.ID, k -> Cell.of(taskName(k)).with(k.state().equals("RUNNING") ? Icon.OK : k.state().equals("WAITING") ? Icon.WARN : Icon.NONE,
                    k.state().equals("RUNNING") ? Theme.MINT : k.state().equals("WAITING") ? Theme.AMBER : Theme.FAINT))
            .textFrom(420, "tasks.col.thread", 80, 2, null, k -> Cell.quiet(k.executor() == null ? Num.NONE : Names.thread(k.executor().name())))
            .textFrom(330, "tasks.col.state", 56, 1, null, k -> Cell.quiet(ui.say.or("state." + k.state(), k.state())))
            .number("tasks.col.queued", 56, 380, TaskQuery.Sort.QUEUED, k -> Cell.quiet(num.ms(k.queued())))
            .number("tasks.col.duration", 60, TaskQuery.Sort.DURATION, k -> Cell.of(num.ms(k.duration()), k.duration().orElse(0) > Hub.BUDGET ? Theme.AMBER : Theme.INK)
                    .with(k.duration().orElse(Double.NaN) / Hub.BUDGET));

    private String taskName(TaskInfo k) {
        String type = ui.say.or("task." + k.type(), k.type());
        WorldObjectRef o = k.owner();
        if (o == null || k.type().equals("server-tick") || k.type().equals("save")) return type;
        String name = Names.object(ui.say, o);
        return switch (k.type()) {
            case "group", "machine" -> name;                                      // the owner already says what it is
            case "network-tick" -> t("task.network-tick.of", o.id().replaceFirst("^net:", ""));
            case "region-round" -> {
                int h = o.id().lastIndexOf('#');
                yield h > 0 ? t("task.region-round.of", o.id().substring(h + 1), Names.dim(o.id().substring(0, h))) : type;
            }
            default -> type + ": " + name;
        };
    }

    private void tasks(Rect r) {
        Flow f = new Flow(r.x(), r.y(), r.right(), Ui.BUTTON);
        TaskQuery.View v = ui.select(f.take(150), t("tasks.view"), List.of(TaskQuery.View.TASKS, TaskQuery.View.REGIONS, TaskQuery.View.GROUPS, TaskQuery.View.NETWORKS, TaskQuery.View.EXECUTORS),
                kind, k -> t("tasks.view." + k.name()));
        if (v != kind) { kind = v; taskId = null; tasks.select(null); }
        ui.field(f.take(Math.min(170, r.w() / 3)), "tasks.filter", filter, t("mach.filter"));
        String text = filter.text().trim();
        TaskQuery q = new TaskQuery(kind, text.isEmpty() ? null : text, (TaskQuery.Sort) tasks.sort(), PageRequest.first(200));
        Live<net.nestworld.inspector.sdk.model.Page<TaskInfo>> l = data().poll(new Request.Tasks(q), 2000);
        if (l.has()) ui.line(t("num.of", num.whole(l.value().items().size()), num.whole(l.value().total())), f.rest(50), Theme.FAINT);
        Rect body = r.dropTop(f.bottom() - r.y() + 6);
        Two t = two(body, taskId != null, 280);
        List<TaskInfo> rows = l.has() ? new ArrayList<>(l.value().items()) : new ArrayList<>();
        if (!tasks.descending()) java.util.Collections.reverse(rows);                       // the SDK sorts one way only
        if (tasks.sort() == TaskQuery.Sort.ID) java.util.Collections.reverse(rows);
        TaskInfo chosen = tasks.shown(rows);
        if (t.list() != null && !empty(t.list(), l)) {
            if (rows.isEmpty()) nothing(t.list(), t(text.isEmpty() ? "tasks.none" : "mach.none.filter"));
            else {
                TaskInfo hit = tasks.draw(ui, t.list(), "tasks", rows);
                if (hit != null) { taskId = hit.ref().id(); chosen = hit; detail.to(0); }
                stale(t.list().top(12), l);
            }
        }
        if (t.detail() != null) {
            Rect d = backTo(t, this::back);
            if (chosen != null) task(d, chosen);
        }
    }

    private void task(Rect r, TaskInfo k) {
        Rect in = ui.beginScroll(r, detail);
        int x = in.x(), y = in.y(), w = in.w();
        for (String s : ui.wrap(taskName(k), w)) { ui.bold(s, x, y, Theme.INK); y += 11; }
        y += 3;
        y = pair(t("object.state"), ui.say.or("state." + k.state(), k.state()), k.state().equals("WAITING") ? Theme.AMBER : Theme.INK, x, y, w);
        y = pair(t("reg.thread"), k.executor() == null ? Num.NONE : Names.thread(k.executor().name()), x, y, w);
        y = pair(t("tasks.duration"), num.ms(k.duration()), x, y, w);
        y = pair(t("tasks.cputime"), num.ms(k.cpu()), x, y, w);
        y = pair(t("tasks.queued"), num.ms(k.queued()), x, y, w);
        if (k.progress().isKnown()) y = pair(t("tasks.progress"), num.share(k.progress().value()), x, y, w);
        if (!k.waitingOn().isEmpty()) {
            y = heading(t("tasks.waitingon"), x, y + 6, w);
            for (String s : k.waitingOn()) y += ui.para(s, x, y, w, Theme.INK) + 2;
        }
        if (!k.dependencies().isEmpty()) {
            y = heading(t("tasks.after"), x, y + 6, w);
            int n = 0;
            for (WorldObjectRef d : k.dependencies()) {
                if (++n > 10) { y += ui.para(t("overview.more", num.whole(k.dependencies().size() - 10)), x, y, w, Theme.FAINT); break; }
                if (ui.link(x, y, Names.object(ui.say, d), w)) { tasks.select(d.id()); taskId = d.id(); detail.to(0); }
                y += 13;
            }
        }
        Flow f = new Flow(x, y + 6, x + w, Ui.BUTTON);
        WorldObjectRef o = k.owner();
        if (o != null && o.kind() == WorldObjectRef.Kind.REGION && o.id().lastIndexOf('#') > 0 && hub.allowed(Tab.REGIONS)) {
            int h = o.id().lastIndexOf('#');
            String s = t("mach.region");
            if (ui.button(f.take(ui.buttonWidth(s)), s)) {
                try { hub.open(Tab.REGIONS, new RegionId(o.id().substring(0, h), Integer.parseInt(o.id().substring(h + 1)))); } catch (NumberFormatException e) { /* an id of another shape */ }
            }
        } else if (o != null && (o.kind() == WorldObjectRef.Kind.MACHINE || o.kind() == WorldObjectRef.Kind.GROUP || o.kind() == WorldObjectRef.Kind.NETWORK)) {
            String s = t("reg.map");
            if (ui.button(f.take(ui.buttonWidth(s)), s)) hub.open(Tab.MAP, o);
        }
        y = f.bottom() + 6;
        y += ui.para(t("tasks.viewonly"), x, y, w, Theme.FAINT);
        ui.endScroll(y + 4);
    }

    // ------------------------------------------------------------------ MAIN-DEPS

    private static final String[] RETURNS = {"stockReturns", "submitRefusals", "demotedGroups", "releasedGroups", "verifyFailures"};
    private final Table<DependencyGraph.Node> nodes = new Table<DependencyGraph.Node>().by(DependencyGraph.Node::id).sorted("share", true)
            .text("deps.col.group", 90, 3, "id", k -> Cell.of(k.id()).with(k.state().equals("ACTIVE") ? Icon.OK : Icon.WARN, k.state().equals("ACTIVE") ? Theme.MINT : Theme.AMBER))
            .textFrom(400, "deps.col.dimension", 60, 1, null, k -> Cell.quiet(Names.dim(k.dimension())))
            .number("deps.col.blocks", 46, "blocks", k -> Cell.quiet(num.whole(k.positions())))
            .number("deps.col.workers", 46, 320, "workers", k -> Cell.quiet(num.whole(k.workers())))
            .number("deps.col.share", 56, "share", k -> Cell.of(num.share(k.share().orElse(Double.NaN)), k.share().orElse(0) > .5 ? Theme.AMBER : Theme.INK).with(k.share().orElse(Double.NaN)));

    private void mainDeps(Rect r) {
        Live<MainDepsSummary> l = data().poll(new Request.MainDepsOverview(), 4000);
        if (empty(r, l)) return;
        MainDepsSummary s = l.value();
        Live<DependencyGraph> g = data().poll(new Request.MainDepsGraph(graphPage, NODES), 6000);
        List<DependencyGraph.Node> rows = new ArrayList<>(g.has() ? g.value().nodes() : s.largest());
        rows.sort((a, b) -> {
            int c = "id".equals(nodes.sort()) ? a.id().compareTo(b.id()) : "blocks".equals(nodes.sort()) ? Integer.compare(a.positions(), b.positions())
                    : "workers".equals(nodes.sort()) ? Integer.compare(a.workers(), b.workers()) : Double.compare(a.share().orElse(-1), b.share().orElse(-1));
            return c == 0 ? a.id().compareTo(b.id()) : nodes.descending() ? -c : c;
        });
        Two t = two(r, nodeId != null, 280);
        DependencyGraph.Node chosen = nodes.shown(rows);
        if (t.list() != null) {
            Rect list = t.list();
            int y = list.y(), w = list.w();
            boolean on = s.groupsActive();
            ui.icon(on ? Icon.OK : Icon.NONE, list.x(), y + 1, on ? Theme.MINT : Theme.FAINT);
            y += ui.para(t(on ? "deps.on" : !s.hooks() ? "deps.absent" : "deps.off"), list.x() + 12, y, w - 12, Theme.INK) + 3;
            int half = (w - 16) / 2, x2 = list.x() + half + 16, a = y, b = y;
            a = pair(t("deps.active"), t("num.of", num.whole(s.active()), num.whole(s.groups())), list.x(), a, half);
            a = pair(t("deps.independent"), num.whole(s.independent()), list.x(), a, half);
            a = pair(t("deps.time"), num.ms(s.groupTimeMs()), list.x(), a, half);
            long bad = 0;
            for (long v : s.activeConflicts().values()) bad += v;
            b = pair(t("deps.conflicts"), bad == 0 ? t("deps.conflicts.none") : num.whole(bad), bad == 0 ? Theme.INK : Theme.RED_TEXT, x2, b, half);
            long back = 0;
            StringBuilder why = new StringBuilder();
            for (String k : RETURNS) {
                long v = s.returnsToMain().getOrDefault(k, 0L);
                back += v;
                if (v > 0) why.append(why.length() == 0 ? "" : "\n").append(ui.say.or("deps.return." + k, k)).append(": ").append(num.whole(v));
            }
            for (Map.Entry<String, Integer> e : new TreeMap<>(s.returnReasons()).entrySet()) why.append('\n').append(e.getKey()).append(": ").append(num.whole(e.getValue()));
            Rect line = new Rect(x2, b - 1, half, 12);
            b = pair(t("deps.returns"), num.whole(back), back > 0 ? Theme.AMBER : Theme.INK, x2, b, half);
            ui.tip(line, why.length() == 0 ? t("deps.returns.tip") : why.toString());
            var wait = s.cost().get("mainAwaitMs");
            if (wait != null) b = pair(t("deps.wait"), num.ms(wait), x2, b, half);
            list = list.dropTop(Math.max(a, b) - list.y() + 8);
            if (g.has() && (g.value().hasNext() || graphPage > 0)) {
                Rect foot = list.foot(16);
                list = list.dropFoot(20);
                Flow f = new Flow(foot.x(), foot.y(), foot.right(), Ui.BUTTON);
                if (ui.button(f.take(ui.buttonWidth(t("page.before"))), t("page.before"), Ui.Look.PLAIN, graphPage > 0)) graphPage--;
                if (ui.button(f.take(ui.buttonWidth(t("page.next"))), t("page.next"), Ui.Look.PLAIN, g.value().hasNext())) graphPage++;
                ui.line(t("num.of", num.whole((long) graphPage * NODES + rows.size()), num.whole(g.value().total())), f.rest(40), Theme.FAINT);
            }
            if (rows.isEmpty()) nothing(list, t("deps.none"));
            else {
                DependencyGraph.Node hit = nodes.draw(ui, list, "deps", rows);
                if (hit != null) { nodeId = hit.id(); chosen = hit; detail.to(0); }
            }
        }
        if (t.detail() != null) {
            Rect d = backTo(t, this::back);
            if (chosen != null) node(d, chosen, g.has() ? g.value() : null);
        }
    }

    private void node(Rect r, DependencyGraph.Node k, DependencyGraph g) {
        Rect in = ui.beginScroll(r, detail);
        int x = in.x(), y = in.y(), w = in.w();
        for (String s : ui.wrap(t("object.GROUP") + " " + k.id(), w)) { ui.bold(s, x, y, Theme.INK); y += 11; }
        y += 3;
        y = pair(t("object.state"), ui.say.or("deps.state." + k.state(), k.state()), k.state().equals("ACTIVE") ? Theme.INK : Theme.AMBER, x, y, w);
        if (k.reason() != null && !k.reason().isEmpty()) y += ui.para(said(k.reason()), x, y, w, Theme.MUTED) + 2;
        y = pair(t("reg.dimension"), Names.dim(k.dimension()), x, y, w);
        y = pair(t("deps.blocks"), num.whole(k.positions()), x, y, w);
        y = pair(t("deps.machines"), num.whole(k.workers()), x, y, w);
        y = pair(t("deps.share"), num.share(k.share().orElse(Double.NaN)), k.share().orElse(0) > .5 ? Theme.AMBER : Theme.INK, x, y, w);
        y = pair(t("deps.jobs"), num.count(k.jobs()), x, y, w);
        y = pair(t("deps.failures"), num.whole(k.tickFailures()), k.tickFailures() > 0 ? Theme.AMBER : Theme.INK, x, y, w);
        if (k.share().orElse(0) > .5) y += ui.para(t("deps.big"), x, y + 2, w, Theme.MUTED) + 4;
        int[] b = k.bounds();
        if (b != null && b.length >= 6) {
            String s = t("reg.map");
            if (ui.button(new Rect(x, y + 4, ui.buttonWidth(s), Ui.BUTTON), s))
                hub.open(Tab.MAP, new Place(k.dimension(), Math.floorDiv((b[0] + b[3]) / 2, 16), 0, Math.floorDiv((b[2] + b[5]) / 2, 16), true));
            y += 24;
        }
        if (!k.types().isEmpty()) {
            y = heading(t("deps.types"), x, y + 6, w);
            List<Map.Entry<String, Integer>> l = new ArrayList<>(k.types().entrySet());
            l.sort(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()));
            for (Map.Entry<String, Integer> e : l.subList(0, Math.min(8, l.size()))) y = pair(Names.type(e.getKey()), num.whole(e.getValue()), x, y, w);
            if (l.size() > 8) y += ui.para(t("overview.more", num.whole(l.size() - 8)), x, y, w, Theme.FAINT);
        }
        List<DependencyGraph.Edge> links = new ArrayList<>();
        if (g != null) for (DependencyGraph.Edge e : g.edges()) if (e.from().equals(k.id()) || e.to().equals(k.id())) links.add(e);
        if (!links.isEmpty()) {
            y = heading(t("deps.links"), x, y + 6, w);
            for (DependencyGraph.Edge e : links.subList(0, Math.min(12, links.size()))) {
                String other = e.from().equals(k.id()) ? e.to() : e.from();
                if (ui.link(x, y, other, w)) { nodes.select(other); nodeId = other; detail.to(0); }
                y += 12;
                y += ui.para(ui.say.or("deps.link." + e.type(), e.type()) + (e.resource().isEmpty() ? "" : ": " + e.resource()), x + 6, y, w - 6, Theme.FAINT) + 3;
            }
        }
        ui.endScroll(y + 4);
    }
}
