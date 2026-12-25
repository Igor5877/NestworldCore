package net.nestworld.inspector.gui.pages;

import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Tab;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.gui.logic.Names;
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
import net.nestworld.inspector.sdk.model.ActionDescriptor;
import net.nestworld.inspector.sdk.model.BlockContext;
import net.nestworld.inspector.sdk.model.Health;
import net.nestworld.inspector.sdk.model.MachinePinState;
import net.nestworld.inspector.sdk.model.MachineQuery;
import net.nestworld.inspector.sdk.model.MachineSummary;
import net.nestworld.inspector.sdk.model.MachineSummary.Kind;
import net.nestworld.inspector.sdk.model.OwnershipScope;
import net.nestworld.inspector.sdk.model.PageRequest;
import net.nestworld.inspector.sdk.model.Permission;
import net.nestworld.inspector.sdk.model.QuarantineReport;
import net.nestworld.inspector.sdk.model.RegionId;
import net.nestworld.inspector.sdk.model.SleepReport;
import net.nestworld.inspector.sdk.model.SortDirection;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.world.WorldObject;

/** What the machines cost, and everything about one of them. */
public final class MachinesPage extends ObjectView {
    private enum Part { COST, BLOCK, PINS, QUARANTINE, SLEEP }

    private static final int PAGE = 100;
    private static final List<Kind> GROUPS = List.of(Kind.TYPE, Kind.MOD, Kind.DIMENSION, Kind.REGION, Kind.CHUNK, Kind.INDIVIDUAL);
    private Part part = Part.COST;
    private Kind group = Kind.TYPE;
    private final Field filter = new Field(64);
    private String mod;
    private int pages = 1;
    private final Map<Kind, Table<MachineSummary>> tables = new EnumMap<>(Kind.class);
    private MachineSummary chosen;
    private final Scroll detail = new Scroll(), blocks = new Scroll();
    private String pinMod;
    private int quarantined = -1;
    private String sleeper;

    public MachinesPage(Hub hub) { super(hub); }

    @Override
    public void reset() {
        chosen = null;
        mod = null;
        pages = 1;
        quarantined = -1;
        sleeper = null;
        pinMod = null;
    }

    @Override
    public void show(Object target) {
        if ("quarantine".equals(target)) part = Part.QUARANTINE;
        if ("pins".equals(target)) part = Part.PINS;
        if ("block".equals(target)) part = Part.BLOCK;
        if ("cost".equals(target)) part = Part.COST;
        if ("sleep".equals(target)) part = Part.SLEEP;
    }

    @Override
    public boolean back() {
        if (part == Part.COST && chosen != null) { chosen = null; tables.values().forEach(t -> t.select(null)); return true; }
        if (part == Part.QUARANTINE && quarantined >= 0) { quarantined = -1; return true; }
        if (part == Part.SLEEP && sleeper != null) { sleeper = null; return true; }
        return false;
    }

    private List<Part> parts() {
        List<Part> l = new ArrayList<>();
        if (can(Permission.VIEW_ALL_MACHINES)) l.add(Part.COST);
        l.add(Part.BLOCK);
        if (can(Permission.VIEW_SERVER)) { l.add(Part.PINS); l.add(Part.QUARANTINE); l.add(Part.SLEEP); }
        return l;
    }

    @Override
    public void draw(Rect r) {
        List<Part> l = parts();
        if (!l.contains(part)) part = l.get(0);
        Flow f = Hub.controls(title(r, t("tab.machines")));
        if (l.size() > 1) part = l.get(ui.tabs(f, l.stream().map(p -> t("mach.part." + p.name().toLowerCase(java.util.Locale.ROOT))).toList(), l.indexOf(part)));
        if (!session().isDemo() && hub.host.here() != null && can(Permission.VIEW_SERVER)) {
            String s = t("mach.near");
            Rect b = f.take(ui.buttonWidth(s));
            if (ui.button(b, s, Ui.Look.QUIET, true)) hub.leave(() -> { if (!hub.host.openNearby()) hub.toast(t("mach.near.no"), false); });
            ui.tip(b, t("mach.near.tip"));
        }
        Rect body = r.dropTop(f.bottom() - r.y() + 7);
        switch (part) {
            case COST -> cost(body);
            case BLOCK -> block(body);
            case PINS -> pins(body);
            case QUARANTINE -> quarantine(body);
            case SLEEP -> sleep(body);
        }
    }

    // ------------------------------------------------------------------ cost

    private static boolean area(Kind k) { return k == Kind.DIMENSION || k == Kind.REGION || k == Kind.CHUNK; }

    private String name(MachineSummary m) {
        return switch (m.kind()) {
            case MOD -> m.mod();
            case DIMENSION -> Names.dim(m.dimension());
            case REGION -> { int h = m.id().lastIndexOf('#'); yield h < 0 ? m.id() : Names.dim(m.id().substring(0, h)) + " " + m.id().substring(h); }
            case CHUNK -> { Place p = Place.of(m.id()); yield p == null ? m.id() : Names.dim(p.dimension()) + " " + p.text(); }
            default -> Names.type(m.type());
        };
    }

    private Table<MachineSummary> table(Kind k) {
        return tables.computeIfAbsent(k, x -> {
            Table<MachineSummary> t = new Table<MachineSummary>().by(MachineSummary::id).sorted(MachineQuery.Sort.COST, true)
                    .text("mach.col." + x.name().toLowerCase(java.util.Locale.ROOT), 90, 3, MachineQuery.Sort.ID, m -> Cell.of(name(m)));
            if (x == Kind.INDIVIDUAL) {                                          // the same type many times: the place tells them apart
                t.textFrom(1, "mach.col.where", 80, 1, null, m -> Cell.quiet(m.x() + " " + m.y() + " " + m.z()));
                t.textFrom(430, "mach.col.owner", 60, 1, null, m -> Cell.quiet(m.owner() == null ? Num.NONE : m.owner()));
            }
            if (!area(x)) t.textFrom(x == Kind.INDIVIDUAL ? 400 : 300, "mach.col.mode", 60, 1, null, m -> Cell.quiet(ui.say.or("mode." + m.mode() + ".short", ui.say.or("mode." + m.mode(), m.mode()))));
            if (x != Kind.INDIVIDUAL) t.number(area(x) ? "col.chunks" : "mach.col.count", 48, MachineQuery.Sort.COUNT, m -> Cell.quiet(num.count(m.count())));
            t.number("mach.col.share", 44, x == Kind.INDIVIDUAL ? 340 : 0, null, m -> Cell.quiet(num.share(m.share().orElse(Double.NaN))));
            return t.number("mach.col.cost", 62, MachineQuery.Sort.COST, m -> Cell.of(num.ms(Num.perTick(m.msPerTick())), m.health() == Health.CRITICAL ? Theme.RED_TEXT : Theme.INK)
                    .with(m.share().orElse(Double.NaN)));
        });
    }

    private void cost(Rect r) {
        Flow f = new Flow(r.x(), r.y(), r.right(), Ui.BUTTON);
        Kind g = ui.select(f.take(140), t("mach.group"), GROUPS, group, k -> t("mach.by." + k.name().toLowerCase(java.util.Locale.ROOT)));
        if (g != group) { group = g; pages = 1; chosen = null; }
        String before = filter.text();
        if (!area(group)) {
            ui.field(f.take(Math.min(170, r.w() / 3)), "mach.filter", filter, t("mach.filter"));
            if (!before.equals(filter.text())) pages = 1;
            if (mod != null) {
                String s = t("mach.only", mod);
                if (ui.button(f.take(ui.buttonWidth(Icon.CLOSE, s)), Icon.CLOSE, s, Ui.Look.QUIET, true, false)) mod = null;
            }
        }
        Table<MachineSummary> table = table(group);
        String text = filter.isEmpty() || area(group) ? null : filter.text().trim();
        MachineQuery q = new MachineQuery(group, OwnershipScope.SERVER, area(group) ? null : mod, text == null || text.isEmpty() ? null : text, (MachineQuery.Sort) table.sort(),
                table.descending() ? SortDirection.DESCENDING : SortDirection.ASCENDING, PageRequest.first(PAGE));
        List<MachineSummary> rows = new ArrayList<>();
        Live<net.nestworld.inspector.sdk.model.Page<MachineSummary>> first = null, last = null;
        for (int i = 0; i < pages; i++) {
            Live<net.nestworld.inspector.sdk.model.Page<MachineSummary>> l = data().poll(new Request.MachineTop(q), i == 0 ? 4000 : 10_000);
            if (first == null) first = l;
            last = l;
            if (!l.has()) break;
            rows.addAll(l.value().items());
            if (!l.value().hasNext()) break;
            q = q.withPage(q.page().next(l.value()));
        }
        if (first.has()) ui.line(t("num.of", num.whole(rows.size()), num.whole(first.value().total())), f.rest(50), Theme.FAINT);
        Rect body = r.dropTop(f.bottom() - r.y() + 6);
        Two t = two(body, chosen != null, 280);
        if (t.list() != null) {
            Rect list = t.list();
            if (!empty(list, first)) {
                stale(r.top(12), first);
                if (last.has() && last.value().hasNext() && pages < 10) {
                    String s = t("mach.more");
                    if (ui.button(list.foot(16).left(ui.buttonWidth(s)), s)) pages++;
                    list = list.dropFoot(20);
                }
                if (rows.isEmpty()) nothing(list, t(text != null || mod != null ? "mach.none.filter" : "mach.none"));
                else {
                    table.shown(rows);
                    MachineSummary hit = table.draw(ui, list, "machines", rows);
                    if (hit != null) { chosen = hit; detail.to(0); }
                }
            }
        }
        if (t.detail() != null) {
            Rect d = backTo(t, this::back);
            MachineSummary now = rows.isEmpty() ? null : chosen == null ? table.shown(rows) : table.selected(rows);   // newest numbers of the same thing
            if (now != null || chosen != null) summary(d, now == null ? chosen : now);
        }
    }

    private void summary(Rect r, MachineSummary m) {
        Rect k = ui.beginScroll(r, detail);
        int x = k.x(), y = k.y(), w = k.w();
        for (String s : ui.wrap(name(m), w)) { ui.bold(s, x, y, Theme.INK); y += 11; }
        y += 4;
        y = pair(t("mach.cost"), num.ms(Num.perTick(m.msPerTick())), x, y, w);
        y = pair(t(area(m.kind()) ? "mach.share.all" : "mach.share.main"), num.share(m.share().orElse(Double.NaN)), x, y, w);
        if (m.kind() != Kind.INDIVIDUAL) y = pair(t(area(m.kind()) ? "mach.chunks" : "mach.count"), num.count(m.count()), x, y, w);
        if (m.count() > 1 && m.msPerTick().isKnown() && !area(m.kind())) y = pair(t("mach.each"), num.dec(Num.perTick(m.msPerTick()) * 1000 / m.count(), 1) + " " + t("unit.us"), x, y, w);
        if (m.mode() != null && !m.mode().equals("UNKNOWN")) {
            y = pair(t("object.mode"), ui.say.or("mode." + m.mode(), m.mode()), x, y, w);
            if ("ms/s".equals(m.msPerTick().unit())) y += ui.para(t("mach.mainonly"), x, y, w, Theme.FAINT) + 3;      // a real server counts the main thread here
            else if (ui.say.has("mode." + m.mode() + ".more")) y += ui.para(t("mode." + m.mode() + ".more"), x, y, w, Theme.FAINT) + 3;
        }
        if (m.owner() != null) y = pair(t("mach.owner"), m.shared() ? t("mach.shared", m.owner()) : m.owner(), x, y, w);
        Flow f = new Flow(x, y + 6, x + w, Ui.BUTTON);
        switch (m.kind()) {
            case MOD -> {
                String s = t("mach.types");
                if (ui.button(f.take(ui.buttonWidth(s)), s)) { mod = m.mod(); group = Kind.TYPE; chosen = null; pages = 1; }
                pinMod(f, m.mod(), pinned(m.mod()));
            }
            case TYPE -> {
                String s = t("mach.each.show");
                if (ui.button(f.take(ui.buttonWidth(s)), s)) { filter.set(m.type()); mod = null; group = Kind.INDIVIDUAL; chosen = null; pages = 1; }
            }
            case DIMENSION -> { if (ui.button(f.take(ui.buttonWidth(t("tab.regions"))), t("tab.regions"))) hub.open(Tab.REGIONS, m.dimension()); }
            case REGION -> {
                int h = m.id().lastIndexOf('#');
                if (h > 0 && ui.button(f.take(ui.buttonWidth(t("mach.region"))), t("mach.region"))) {
                    try { hub.open(Tab.REGIONS, new RegionId(m.id().substring(0, h), Integer.parseInt(m.id().substring(h + 1)))); } catch (NumberFormatException e) { /* an id of another shape */ }
                }
            }
            default -> {
                Place p = Place.of(m.id());
                if (p != null && ui.button(f.take(ui.buttonWidth(t("reg.map"))), t("reg.map"))) hub.open(Tab.MAP, p);
                if (p != null && m.kind() == Kind.INDIVIDUAL) pinButton(f, p, m.type(), "MAIN".equals(m.mode()));
            }
        }
        y = f.bottom() + 8;
        y += ui.para(t(area(m.kind()) ? "mach.note.area" : "mach.note.main"), x, y, w, Theme.FAINT);
        ui.endScroll(y + 4);
    }

    // ------------------------------------------------------------------ the block in front

    private void block(Rect r) {
        Request.BlockContextOf ask = new Request.BlockContextOf(null, 0, 0, 0, 20);
        Live<BlockContext> l = data().once(ask);
        Rect k = ui.beginScroll(r, blocks);
        int x = k.x(), y = k.y(), w = Math.min(k.w(), 460);
        y += ui.para(t("block.what"), x, y, w, Theme.FAINT) + 6;
        String s = t("block.again");
        if (ui.button(new Rect(x, y, ui.buttonWidth(Icon.AGAIN, s), Ui.BUTTON), Icon.AGAIN, s, Ui.Look.PLAIN, !l.busy(), false)) {
            data().refresh(ask);
            BlockContext old = l.value();
            if (old != null && old.pos() != null && old.pos().length == 3) data().refresh(new Request.ObjectsAt(old.dimension(), old.pos()[0], old.pos()[1], old.pos()[2]));
        }
        y += 24;
        if (!l.has() || l.failed()) {
            why(new Rect(x, y, w, 70), l);
            ui.endScroll(y + 76);
            return;
        }
        BlockContext b = l.value();
        if (!b.hit()) {
            y += ui.para(t("block.none"), x, y, w, Theme.MUTED);
            if (b.reason() != null && !b.reason().isEmpty()) y += ui.para(said(b.reason()), x, y + 3, w, Theme.FAINT) + 3;
            ui.endScroll(y);
            return;
        }
        if (!b.visible()) {
            y += ui.para(t("block.hidden"), x, y, w, Theme.MUTED);
            ui.endScroll(y);
            return;
        }
        int[] p = b.pos();
        net.nestworld.inspector.gui.Host.Seen seen = session().isDemo() || p == null || p.length != 3 ? null : hub.host.seen(b.dimension(), p[0], p[1], p[2]);
        ui.large(ui.fit(seen == null ? Names.type(b.block()) : seen.name(), (int) (w / 1.5f), true), x, y, Theme.INK, 1.5f, true);
        y += 17;
        if (seen != null) y = pair(t("block.id"), b.block(), x, y, w);
        if (p != null && p.length == 3) y = pair(t("block.at"), Names.dim(b.dimension()) + "  " + p[0] + " " + p[1] + " " + p[2], x, y, w);
        if (b.blockEntity() == null || b.blockEntity().isEmpty()) y = pair(t("block.entity"), t("block.entity.none"), x, y, w);
        else if (!b.blockEntity().equals(b.block())) y = pair(t("block.entity"), Names.type(b.blockEntity()), x, y, w);
        if (b.regionId() != Integer.MIN_VALUE) y = pair(t("object.region"), "#" + b.regionId(), x, y, w);
        if (b.regionMode() != null && !b.regionMode().isEmpty()) y = pair(t("reg.mode"), ui.say.or("pace." + b.regionMode(), b.regionMode()), x, y, w);
        if (b.executor() != null && !b.executor().isEmpty()) y = pair(t("reg.thread"), Names.thread(b.executor()), x, y, w);
        if (b.chunkMsPerSecond().isKnown()) y = pair(t("block.chunk"), num.measure(b.chunkMsPerSecond()), x, y, w);
        if (b.sleep() != null && !b.sleep().isEmpty()) y = pair(t("block.sleep"), ui.say.or("sleep." + b.sleep().replace(' ', '_'), b.sleep()), x, y, w);
        y += 4;
        String d = b.diagnosis() == null ? "" : b.diagnosis();
        boolean held = d.startsWith("quarantined") || !b.quarantine().isEmpty();
        ui.icon(held ? Icon.BAD : Icon.NONE, x, y + 1, held ? Theme.RED_TEXT : Theme.FAINT);
        y += ui.para(held ? t("block.quarantined") : d.isEmpty() || d.equals("cause_unknown") ? t("block.unknown") : d, x + 12, y, w - 12, held ? Theme.INK : Theme.MUTED);
        if (held && ui.link(x + 12, y + 2, t("block.quarantine.help"), w - 12)) hub.open(Tab.HELP, session().staff() ? "core.quarantine" : "core.player-quarantine");
        if (held) y += 14;
        y += 10;
        if (p != null && p.length == 3) {
            Live<List<WorldObject>> lo = data().once(new Request.ObjectsAt(b.dimension(), p[0], p[1], p[2]));
            if (lo.has()) for (WorldObject o : lo.value()) {
                ui.fill(x, y, w, 1, Theme.EDGE);
                y = object(o, b.blockEntity(), true, x, y + 8, w) + 6;
            }
        }
        ui.endScroll(y + 4);
    }

    // ------------------------------------------------------------------ pins

    private boolean pinned(String namespace) {
        Live<MachinePinState> l = data().poll(new Request.Pins(), 10_000);
        if (l.has()) for (MachinePinState.Pin p : l.value().mods()) if (p.id().equals(namespace) && p.inspectorOwned()) return true;
        return false;
    }

    private void pinMod(Flow f, String namespace, boolean remove) {
        ActionDescriptor a = action("core.pin.mod.session");
        if (a == null || namespace == null || namespace.isEmpty()) return;
        String s = t(remove ? "pin.remove" : "pin.mod");
        Rect b = f.take(ui.buttonWidth(s));
        if (ui.button(b, s, Ui.Look.PLAIN, offered(b, a)))
            hub.act(t(remove ? "pin.remove.title" : "pin.mod.title"), s, a.id(), Map.of("namespace", namespace, "op", remove ? "remove" : "add"), null);
    }

    private void pins(Rect r) {
        Live<MachinePinState> l = data().poll(new Request.Pins(), 5000);
        int y = r.y() + ui.para(t("pin.what"), r.x(), r.y(), Math.min(r.w(), 560), Theme.FAINT) + 6;
        Flow f = new Flow(r.x(), y, r.right(), Ui.BUTTON);
        ActionDescriptor a = action("core.pin.mod.session");
        if (a != null) {
            TreeSet<String> mods = new TreeSet<>();
            for (ActionDescriptor.Parameter p : a.parameters()) if (p.name().equals("namespace")) mods.addAll(p.values());
            if (can(Permission.VIEW_ALL_MACHINES)) {
                var top = data().once(new Request.MachineTop(MachineQuery.topByCost(Kind.MOD, 200)));
                if (top.has()) for (MachineSummary m : top.value().items()) if (m.mod() != null && !m.mod().isEmpty()) mods.add(m.mod());
            }
            if (pinMod == null && !mods.isEmpty()) pinMod = mods.first();
            pinMod = ui.select(f.take(150), t("pin.choose"), new ArrayList<>(mods), pinMod, m -> m);
            pinMod(f, pinMod, false);
        }
        Rect body = r.dropTop(f.bottom() - r.y() + 8);
        if (empty(body, l)) return;
        MachinePinState s = l.value();
        Rect k = ui.beginScroll(body, detail);
        y = k.y();
        int w = Math.min(k.w(), 560);
        y = pinList("pin.mods", s.mods(), true, k.x(), y, w);
        y = pinList("pin.types", s.blockEntityTypes(), false, k.x(), y, w);
        y = pinList("pin.entities", s.entityTypes(), false, k.x(), y, w);
        y = pair(t("pin.positions"), num.count(s.positionPins()), k.x(), y, w);
        if (s.truncated()) y += ui.para(t("pin.truncated"), k.x(), y, w, Theme.FAINT);
        if (s.mods().isEmpty() && s.blockEntityTypes().isEmpty() && s.entityTypes().isEmpty() && s.positionPins() <= 0) y += ui.para(t("pin.none"), k.x(), y + 4, w, Theme.MUTED) + 4;
        ui.endScroll(y + 4);
    }

    private int pinList(String title, List<MachinePinState.Pin> l, boolean mods, int x, int y, int w) {
        if (l.isEmpty()) return y;
        y = heading(t(title), x, y, w);
        for (MachinePinState.Pin p : l) {
            int right = x + w;
            if (mods && p.inspectorOwned()) {
                ActionDescriptor a = action("core.pin.mod.session");
                String s = t("pin.remove");
                Rect b = new Rect(right - ui.buttonWidth(s), y - 2, ui.buttonWidth(s), 14);
                if (a != null && ui.button(b, s, Ui.Look.PLAIN, offered(b, a))) hub.act(t("pin.remove.title"), s, a.id(), Map.of("namespace", p.id(), "op", "remove"), null);
                right = b.x() - 8;
            }
            ui.line(p.id(), new Rect(x, y, (right - x) / 2, 10), Theme.INK);
            String from = ui.say.or("pin.from." + p.origin(), p.origin());
            if (p.auto() != null && !p.auto().isEmpty()) from = t("pin.auto", net.nestworld.inspector.gui.logic.Said.known(ui.say, p.auto()));
            else if (p.session() != null && !p.session().isEmpty()) from = p.session().startsWith("inspector: ") ? t("pin.by", p.session().substring(11)) : p.session();
            ui.lineRight(from, new Rect(x + (right - x) / 2 + 6, y, (right - x) / 2 - 6, 10), Theme.MUTED);
            y += Ui.ROW + 1;
        }
        return y + 6;
    }

    // ------------------------------------------------------------------ quarantine

    private final Table<QuarantineReport.Entry> held = new Table<QuarantineReport.Entry>().by(QuarantineReport.Entry::id)
            .text("mach.col.type", 100, 3, null, e -> Cell.of(Names.type(e.type())).with(e.state().equals("QUARANTINED") ? Icon.BAD : Icon.NONE, e.state().equals("QUARANTINED") ? Theme.RED_TEXT : Theme.FAINT))
            .textFrom(330, "mach.col.where", 80, 2, null, e -> Cell.quiet(e.pos() == null || e.pos().length < 3 ? t("quar.hidden") : e.pos()[0] + " " + e.pos()[1] + " " + e.pos()[2]))
            .number("quar.failures", 50, null, e -> Cell.quiet(num.count(e.failures())))
            .number("quar.since", 64, null, e -> Cell.quiet(e.sinceMillis() <= 0 ? Num.NONE : num.span(Math.max(0, (session().sourceNow() - e.sinceMillis()) / 1000))));

    private void quarantine(Rect r) {
        Live<QuarantineReport> l = data().stream(new Request.QuarantineState());
        if (empty(r, l)) return;
        QuarantineReport q = l.value();
        int w = Math.min(r.w(), 560);
        int y = r.y() + ui.para(q.enabled() ? t("quar.what", num.whole(q.threshold()), num.span(q.windowMillis() / 1000)) : t("quar.off"), r.x(), r.y(), w, Theme.FAINT) + 8;
        Rect body = r.dropTop(y - r.y());
        if (q.entries().isEmpty()) {
            ui.icon(Icon.OK, body.x(), body.y() + 1, Theme.MINT);
            ui.line(q.hiddenEntries() > 0 ? n("quar.only.hidden", q.hiddenEntries()) : t("quar.none"), new Rect(body.x() + 12, body.y(), body.w() - 12, 10), Theme.MUTED);
            history(q, body.x(), body.y() + 18, w);
            return;
        }
        QuarantineReport.Entry e = null;
        for (QuarantineReport.Entry k : q.entries()) if (k.id() == quarantined) e = k;
        Two t = two(body, e != null, 300);
        if (t.list() != null) {
            QuarantineReport.Entry first = held.shown(q.entries());
            if (e == null) e = first;
            QuarantineReport.Entry hit = held.draw(ui, t.list(), "quarantine", q.entries());
            if (hit != null) { quarantined = hit.id(); detail.to(0); }
        }
        if (t.detail() == null) return;
        Rect d = backTo(t, this::back);
        if (e == null) return;
        Rect k = ui.beginScroll(d, detail);
        int x = k.x();
        w = k.w();
        y = k.y();
        for (String s : ui.wrap(Names.type(e.type()), w)) { ui.bold(s, x, y, Theme.INK); y += 11; }
        y += 3;
        y = pair(t("object.state"), ui.say.or("quar.state." + e.state(), e.state()), x, y, w);
        if (e.pos() != null && e.pos().length == 3) y = pair(t("block.at"), Names.dim(e.dimension()) + "  " + e.pos()[0] + " " + e.pos()[1] + " " + e.pos()[2], x, y, w);
        if (e.region() != Integer.MIN_VALUE) y = pair(t("object.region"), "#" + e.region(), x, y, w);
        y = pair(t("quar.failures.long"), num.count(e.failures()), x, y, w);
        y = pair(t("quar.skipped"), num.count(e.skippedTicks()), x, y, w);
        y = pair(t("quar.since.long"), num.when(e.sinceMillis(), ui.now()), x, y, w);
        for (String[] p : new String[][] {{"quar.reason", e.reason()}, {"quar.note", e.note()}, {"quar.error", e.lastError()}}) {
            if (p[1] == null || p[1].isEmpty()) continue;
            y = heading(t(p[0]), x, y + 6, w);
            y += ui.para(net.nestworld.inspector.gui.logic.Said.known(ui.say, p[1]), x, y - 1, w, Theme.INK);
        }
        Flow f = new Flow(x, y + 8, x + w, Ui.BUTTON);
        for (String[] p : new String[][] {{"core.quarantine.validate", "quar.validate"}, {"core.quarantine.resume", "quar.resume"}}) {
            ActionDescriptor a = action(p[0]);
            if (a == null) continue;
            Rect b = f.take(ui.buttonWidth(t(p[1])));
            if (ui.button(b, t(p[1]), Ui.Look.PLAIN, offered(b, a))) hub.act(t(p[1] + ".title"), t(p[1]), a.id(), Map.of("id", Integer.toString(e.id())), null);
        }
        if (e.pos() != null && e.pos().length == 3) {
            String s = t("reg.map");
            if (ui.button(f.take(ui.buttonWidth(s)), s)) hub.open(Tab.MAP, new Place(e.dimension(), e.pos()[0], e.pos()[1], e.pos()[2], false));
        }
        y = f.bottom() + 8;
        y += ui.para(t("quar.keeps"), x, y, w, Theme.FAINT) + 8;
        y = history(q, x, y, w);
        ui.endScroll(y + 4);
    }

    private int history(QuarantineReport q, int x, int y, int w) {
        if (q.history().isEmpty()) return y;
        y = heading(t("quar.history"), x, y, w);
        int n = 0;
        for (String s : q.history()) {
            if (++n > 12) break;
            y += ui.para(s, x, y, w, Theme.MUTED) + 2;
        }
        return y;
    }

    // ------------------------------------------------------------------ sleep

    private final Table<SleepReport.TypeInfo> asleep = new Table<SleepReport.TypeInfo>().by(SleepReport.TypeInfo::type)
            .text("mach.col.type", 100, 3, null, s -> Cell.of(Names.type(s.type())).with(!s.enabled() ? Icon.NONE : s.mismatches() > 0 ? Icon.WARN : Icon.OK,
                    !s.enabled() ? Theme.FAINT : s.mismatches() > 0 ? Theme.AMBER : Theme.MINT))
            .number("sleep.idle", 60, null, s -> Cell.quiet(s.ticks() <= 0 ? Num.NONE : num.share((double) s.skippedEmptyCallsIfReal() / s.ticks())))
            .number("sleep.saving", 70, null, s -> Cell.of(num.ms(s.savingUpperBoundMs())));

    private void sleep(Rect r) {
        Live<SleepReport> l = data().poll(new Request.SleepState(), 5000);
        int w = Math.min(r.w(), 560);
        String mode = l.has() && l.value().mode() != null ? l.value().mode() : "";
        String more = mode.startsWith("SHADOW") ? " " + t("sleep.shadow") : mode.isEmpty() ? "" : " " + t("why.said", mode);
        int y = r.y() + ui.para(t("sleep.what") + more, r.x(), r.y(), w, Theme.FAINT) + 8;
        Rect body = r.dropTop(y - r.y());
        if (empty(body, l)) return;
        SleepReport s = l.value();
        if (!s.availability().hasValue() || s.types().isEmpty()) {
            nothing(body, s.reason() == null || s.reason().isEmpty() ? t("sleep.none") : said(s.reason()));
            return;
        }
        SleepReport.TypeInfo c = null;
        for (SleepReport.TypeInfo k : s.types()) if (k.type().equals(sleeper)) c = k;
        Two t = two(body, c != null, 290);
        if (t.list() != null) {
            SleepReport.TypeInfo first = asleep.shown(s.types());
            if (c == null) c = first;
            SleepReport.TypeInfo hit = asleep.draw(ui, t.list(), "sleep", s.types());
            if (hit != null) { sleeper = hit.type(); detail.to(0); }
        }
        if (t.detail() == null) return;
        Rect d = backTo(t, this::back);
        if (c == null) return;
        Rect k = ui.beginScroll(d, detail);
        int x = k.x();
        w = k.w();
        y = k.y();
        for (String p : ui.wrap(Names.type(c.type()), w)) { ui.bold(p, x, y, Theme.INK); y += 11; }
        y += 3;
        if (!c.enabled()) {
            y += ui.para(t("sleep.not"), x, y, w, Theme.INK);
            if (c.reasonSleepImpossible() != null) y += ui.para(said(c.reasonSleepImpossible()), x, y, w, Theme.MUTED);
            y += 6;
        }
        y = pair(t("sleep.ticks"), num.whole(c.ticks()), x, y, w);
        y = pair(t("sleep.empty"), num.whole(c.skippedEmptyCallsIfReal()), x, y, w);
        y = pair(t("sleep.saving.long"), num.ms(c.savingUpperBoundMs()), x, y, w);
        y = pair(t("sleep.mismatches"), num.whole(c.mismatches()), c.mismatches() > 0 ? Theme.AMBER : Theme.INK, x, y, w);
        if (!c.wakeEvents().isEmpty()) {
            y = heading(t("sleep.wakes"), x, y + 6, w);
            for (Map.Entry<String, Long> e : new java.util.TreeMap<>(c.wakeEvents()).entrySet()) y = pair(e.getKey(), num.whole(e.getValue()), x, y, w);
        }
        ui.endScroll(y + 4);
    }
}
