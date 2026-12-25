package net.nestworld.inspector.gui.pages;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Page;
import net.nestworld.inspector.gui.Tab;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.gui.logic.Bounds;
import net.nestworld.inspector.gui.logic.Names;
import net.nestworld.inspector.gui.ui.Flow;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Scroll;
import net.nestworld.inspector.gui.ui.Table;
import net.nestworld.inspector.gui.ui.Table.Cell;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.model.ActionDescriptor;
import net.nestworld.inspector.sdk.model.DimensionInfo;
import net.nestworld.inspector.sdk.model.Health;
import net.nestworld.inspector.sdk.model.Measure;
import net.nestworld.inspector.sdk.model.PageRequest;
import net.nestworld.inspector.sdk.model.RegionDetails;
import net.nestworld.inspector.sdk.model.RegionId;
import net.nestworld.inspector.sdk.model.RegionQuery;
import net.nestworld.inspector.sdk.model.RegionSummary;
import net.nestworld.inspector.sdk.model.RoundsReport;
import net.nestworld.inspector.sdk.model.SortDirection;
import net.nestworld.inspector.sdk.spi.Request;

/** The parts of the world that tick on their own threads. */
public final class RegionsPage extends Page {
    private static final List<String> ORDER = List.of("tps", "pacePct", "msptAvg", "msptP95", "msptMax", "roundsExecuted", "slowestPerSec",
            "mainWaitMsPerSec", "tickDebt", "fifoDepth", "mailbox", "outboundPending", "entities");
    private String dimension;
    private RegionId chosen;
    private int limit = 200;
    private final Scroll detail = new Scroll();
    private final Table<RegionSummary> table = new Table<RegionSummary>().by(RegionSummary::regionId)
            .sorted(RegionQuery.Sort.TICK_MS, true)
            .text("reg.col.name", 70, 3, RegionQuery.Sort.ID, r -> {
                Cell c = Cell.of(dimension == null ? Names.dim(r.dimension()) + " #" + r.id() : "#" + r.id());
                return r.health() == Health.CRITICAL ? c.with(Icon.BAD, Theme.RED_TEXT) : r.health() == Health.WARNING ? c.with(Icon.WARN, Theme.AMBER) : c;
            })
            .textFrom(380, "reg.col.where", 76, 2, null, r -> Cell.quiet(where(r)))
            .textFrom(300, "reg.col.mode", 60, 1, null, r -> Cell.quiet(t(r.freeRunning() ? "reg.free" : "reg.barrier")))
            .number("reg.col.chunks", 52, 340, RegionQuery.Sort.CHUNKS, r -> Cell.quiet(size(r)))
            .number("reg.col.entities", 54, RegionQuery.Sort.ENTITIES, r -> Cell.quiet(num.count(r.entities())))
            .number("reg.col.tick", 60, RegionQuery.Sort.TICK_MS, r -> Cell.of(num.ms(r.tickMs()),
                    r.health() == Health.CRITICAL ? Theme.RED_TEXT : r.health() == Health.WARNING ? Theme.AMBER : Theme.INK)
                    .with(r.tickMs().isKnown() ? r.tickMs().value() / Hub.BUDGET : Double.NaN));

    public RegionsPage(Hub hub) { super(hub); }

    @Override
    public void reset() {
        chosen = null;
        dimension = null;
        limit = 200;
        table.select(null);
    }

    @Override
    public void show(Object target) {
        if (target instanceof String d) { dimension = d; choose(null); }
        if (target instanceof RegionId r) { dimension = null; choose(r); }
    }

    @Override
    public boolean back() {
        if (chosen == null) return false;
        choose(null);
        return true;
    }

    private void choose(RegionId r) {
        chosen = r;
        table.select(r);
        detail.to(0);
    }

    private String size(RegionSummary r) { return Bounds.of(r).open() ? "∞" : num.whole(r.chunkCount()); }

    private String where(RegionSummary r) {
        Bounds b = Bounds.of(r);
        return b.whole() ? t("reg.whole") : b.x(num::whole) + ", " + b.z(num::whole);
    }

    @Override
    public void draw(Rect r) {
        Flow f = Hub.controls(title(r, t("tab.regions")));
        List<String> dims = new ArrayList<>();
        dims.add("");
        var o = session().overview();
        if (o.has()) for (DimensionInfo d : o.value().dimensions()) dims.add(d.id());
        String d = ui.select(f.take(130), t("reg.dimension"), dims, dimension == null ? "" : dimension, k -> k.isEmpty() ? t("reg.all") : Names.dim(k));
        String now = d.isEmpty() ? null : d;
        if (!java.util.Objects.equals(now, dimension)) { dimension = now; choose(null); }
        RegionQuery q = new RegionQuery(dimension, 0, (RegionQuery.Sort) table.sort(), table.descending() ? SortDirection.DESCENDING : SortDirection.ASCENDING,
                PageRequest.first(limit));
        Live<net.nestworld.inspector.sdk.model.Page<RegionSummary>> l = data().stream(new Request.RegionList(q));
        if (l.has()) ui.line(n("reg.count", l.value().total()), f.rest(60), Theme.FAINT);
        Rect body = r.dropTop(Math.max(22, f.bottom() - r.y() + 6));
        Two t = two(body, chosen != null, 300);
        if (t.list() != null) list(t.list(), l);
        RegionId shown = chosen;
        if (shown == null && t.list() != null && l.has() && !l.value().items().isEmpty()) shown = table.shown(l.value().items()).regionId();
        if (t.detail() != null) detail(backTo(t, () -> choose(null)), shown);
    }

    private void list(Rect r, Live<net.nestworld.inspector.sdk.model.Page<RegionSummary>> l) {
        if (empty(r, l)) return;
        var p = l.value();
        if (p.items().isEmpty()) { nothing(r, t("reg.none")); return; }
        Rect body = r;
        if (p.hasNext()) {
            body = r.dropFoot(20);
            String s = limit < 500 ? t("reg.more", num.whole(p.items().size()), num.whole(p.total())) : t("reg.much", num.whole(p.items().size()), num.whole(p.total()));
            Rect k = r.foot(16);
            if (limit < 500) {
                if (ui.button(k.left(Math.min(k.w(), ui.buttonWidth(s))), s)) limit = 500;
            } else ui.line(s, k, Theme.FAINT);
        }
        table.shown(p.items());
        RegionSummary hit = table.draw(ui, body, "regions", p.items());
        if (hit != null) { chosen = hit.regionId(); detail.to(0); }
        stale(r.top(12), l);
    }

    private void detail(Rect r, RegionId chosen) {
        if (chosen == null) return;
        Live<RegionDetails> l = data().poll(new Request.RegionDetailsOf(chosen), 2000);
        ui.line(t("region", chosen.id()), new Rect(r.x(), r.y(), r.w(), 10), Theme.INK, 0, true);
        ui.lineRight(Names.dim(chosen.dimension()), new Rect(r.x() + 70, r.y(), r.w() - 70, 10), Theme.MUTED);
        Rect in = r.dropTop(15);
        if (empty(in, l)) return;
        RegionDetails d = l.value();
        RegionSummary s = d.summary();
        Flow f = new Flow(in.x(), in.y(), in.right(), Ui.BUTTON);
        String map = t("reg.map");
        if (ui.button(f.take(ui.buttonWidth(map)), map)) hub.open(Tab.MAP, s);
        ActionDescriptor split = action("core.region.split");
        if (split != null) {
            Rect b = f.take(ui.buttonWidth(t("reg.split")));
            if (ui.button(b, t("reg.split"), Ui.Look.PLAIN, offered(b, split)))
                hub.act(t("reg.split.title", chosen.id()), t("reg.split"), split.id(), Map.of("dimension", chosen.dimension(), "id", Integer.toString(chosen.id())), null);
        }
        Rect view = in.dropTop(f.bottom() - in.y() + 8), k = ui.beginScroll(view, detail);
        int x = k.x(), y = k.y(), w = k.w();
        y = pair(t("reg.mode"), ui.say.or("pace." + d.mode(), d.mode()), x, y, w);
        if (d.executor() != null && !d.executor().isEmpty()) y = pair(t("reg.thread"), Names.thread(d.executor()), x, y, w);
        Bounds sides = Bounds.of(s);
        y = pair(t(sides.open() ? "reg.where.open" : "reg.where"), where(s), x, y, w);
        if (sides.open()) { if (!sides.whole()) y = pair(t("reg.size"), t("reg.size.open"), x, y, w); }
        else y = pair(t("reg.size"), t("reg.size.value", num.whole(s.maxChunkX() - s.minChunkX() + 1), num.whole(s.maxChunkZ() - s.minChunkZ() + 1)), x, y, w);
        if (!d.neighbours().isEmpty()) {
            StringBuilder b = new StringBuilder();
            for (int i : d.neighbours()) b.append(b.length() == 0 ? "#" : ", #").append(i);
            y = pair(t("reg.neighbours"), b.toString(), x, y, w);
        }
        y = heading(t("reg.work"), x, y + 8, w);
        Map<String, Measure> counters = new java.util.HashMap<>(d.counters());
        counters.putIfAbsent("msptAvg", s.tickMs());                                      // an older Core knows these two only
        if (s.entities() >= 0) counters.putIfAbsent("entities", Measure.of(s.entities(), "count"));
        List<String> names = new ArrayList<>(counters.keySet());
        names.sort(java.util.Comparator.comparingInt((String c) -> ORDER.contains(c) ? ORDER.indexOf(c) : 99).thenComparing(c -> c));
        for (String c : names) {
            Measure m = counters.get(c);
            boolean bad = m.isKnown() && (c.equals("tickDebt") && m.value() > 0 || c.startsWith("mspt") && m.value() > Hub.BUDGET || c.equals("pacePct") && m.value() < 90);
            Rect line = new Rect(x, y - 1, w, 12);
            y = pair(ui.say.or("counter." + c, c), num.measure(m), bad ? Theme.AMBER : Theme.INK, x, y, w);
            if (ui.say.has("counter." + c + ".tip")) ui.tip(line, t("counter." + c + ".tip"));
        }
        if (d.unavailable().containsKey("rates")) y += ui.para(t("reg.warming"), x, y, w, Theme.FAINT) + 2;
        if (!d.players().isEmpty()) {
            y = heading(t("reg.players"), x, y + 8, w);
            y += ui.para(String.join(", ", d.players()), x, y, w, Theme.INK);
        }
        y = rounds(chosen, x, y + 8, w);
        ui.endScroll(y + 4);
    }

    /** What the region did not run, or ran late, and why; the Core's own classes. */
    private int rounds(RegionId chosen, int x, int y, int w) {
        Live<RoundsReport> l = data().poll(new Request.Rounds(chosen.dimension(), chosen.id(), 60), 5000);
        y = heading(t("reg.rounds"), x, y, w);
        if (!l.has()) {
            ui.line(net.nestworld.inspector.gui.Why.of(ui.say, l.state(), l.error()).title(), new Rect(x, y, w, 10), Theme.FAINT);
            return y + 12;
        }
        if (l.value().entries().isEmpty()) {
            ui.icon(Icon.OK, x, y + 1, Theme.MINT);
            ui.line(t("reg.rounds.none"), new Rect(x + 12, y, w - 12, 10), Theme.MUTED);
            return y + 12;
        }
        for (RoundsReport.Entry e : l.value().entries()) {
            String units = "BACKPRESSURE_WAIT".equals(e.outcome()) ? num.ms(e.units()) : num.whole(e.units());
            ui.icon(e.loss() && !"save_pause".equals(e.category()) ? Icon.WARN : Icon.NONE, x, y + 1, e.loss() && !"save_pause".equals(e.category()) ? Theme.AMBER : Theme.FAINT);
            int uw = ui.width(units);
            ui.line(ui.say.or("outcome.round." + e.outcome(), e.outcome()), new Rect(x + 12, y - 1, w - 20 - uw, 10), Theme.INK);
            ui.text(units, x + w - uw, y, Theme.INK);
            ui.line(ui.say.or("reason.round." + e.reason(), e.reason()) + ", " + ui.say.or("kind.round." + e.kind(), e.kind()), new Rect(x + 12, y + 9, w - 12, 10), Theme.FAINT);
            y += 23;
        }
        return y;
    }
}
