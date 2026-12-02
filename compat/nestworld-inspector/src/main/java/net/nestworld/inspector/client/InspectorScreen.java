package net.nestworld.inspector.client;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.nestworld.inspector.model.Fmt;
import net.nestworld.inspector.model.GraphMath;
import net.nestworld.inspector.model.InspectorModel;
import net.nestworld.inspector.model.Layout;
import net.nestworld.inspector.model.NbtText;
import net.nestworld.inspector.model.Views;

/**
 * The inspector screen: vanilla widgets, seven tabs. Rendering only — the data and its parsing live in
 * {@link InspectorModel} / {@link Views}, the geometry in {@link Layout} / {@link GraphMath} (unit-tested).
 */
@OnlyIn(Dist.CLIENT)
public final class InspectorScreen extends Screen {
    public static final String[] TABS = {"overview", "dims", "mods", "memory", "pins", "addons", "drops"};
    static final int WHITE = 0xFFFFFFFF, GRAY = 0xFFAAAAAA, HEAD = 0xFFFFDD44, BAD = 0xFFFF6666, GOOD = 0xFF66DD66, PANEL = 0xF2101318;
    static final DateTimeFormatter HMS = DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    static int tab;            // remembered while the game runs
    static int tier;           // 0 = 10 min, 1 = 2 h, 2 = 24 h
    static String selectedDim = "minecraft:overworld";
    static int selectedRegion = Integer.MIN_VALUE;
    private int scroll;
    private final long[] lastRequest = new long[16];
    private List<Layout.Rect> tabRects = List.of();
    private Layout.Rect content;
    private final List<Object[]> clickRows = new ArrayList<>();   // {Rect, Runnable}
    private EditBox pinBox;
    private int lineH;

    public InspectorScreen() {
        super(Component.translatable("nestworld_inspector.title"));
    }

    static InspectorModel model() { return ClientInspector.MODEL; }

    static String tr(String key) { return Component.translatable("nestworld_inspector." + key).getString(); }

    @Override
    protected void init() {
        lineH = font.lineHeight + 2;
        List<String> labels = new ArrayList<>();
        for (String t : TABS) labels.add(Component.translatable("nestworld_inspector.tab." + t).getString());
        tabRects = Layout.tabs(labels, width, font::width);
        for (int i = 0; i < TABS.length; i++) {
            final int idx = i;
            Layout.Rect r = tabRects.get(i);
            Button b = Button.builder(Component.translatable("nestworld_inspector.tab." + TABS[i]), x -> select(idx))
                    .bounds(r.x(), r.y(), r.w(), r.h()).build();
            b.active = i != tab;
            addRenderableWidget(b);
        }
        content = Layout.content(tabRects, width, height, lineH);
        pinBox = null;
        InspectorModel m = model();
        if (m.state() != InspectorModel.State.READY) return;
        switch (TABS[tab]) {
            case "overview", "memory" -> {
                String[] names = {"10m", "2h", "24h"};
                for (int t = 0; t < 3; t++) {
                    final int tt = t;
                    Button b = Button.builder(Component.translatable("nestworld_inspector.tier." + names[t]), x -> {
                        tier = tt;
                        lastRequest[1] = 0;
                        rebuildWidgets();
                    }).bounds(content.right() - (3 - t) * 44, content.y(), 42, 16).build();
                    b.active = t != tier;
                    addRenderableWidget(b);
                }
            }
            case "pins" -> {
                if (m.canWrite()) {
                    pinBox = new EditBox(font, content.x(), content.bottom() - 18, 150, 16, Component.translatable("nestworld_inspector.pins.ns"));
                    pinBox.setMaxLength(64);
                    pinBox.setHint(Component.translatable("nestworld_inspector.pins.ns"));
                    addRenderableWidget(pinBox);
                    addRenderableWidget(Button.builder(Component.translatable("nestworld_inspector.pins.add"), x -> {
                        String ns = pinBox.getValue().trim();
                        if (!ns.isEmpty()) m.pinSession(ns, true);
                    }).bounds(content.x() + 154, content.bottom() - 18, 140, 16).build());
                }
                addRenderableWidget(Button.builder(Component.translatable("nestworld_inspector.refresh"), x -> lastRequest[4] = 0)
                        .bounds(content.right() - 70, content.y(), 70, 16).build());
            }
            case "addons" -> addRenderableWidget(Button.builder(Component.translatable("nestworld_inspector.refresh"), x -> lastRequest[5] = 0)
                    .bounds(content.right() - 70, content.y(), 70, 16).build());
            default -> { }
        }
    }

    private void select(int idx) {
        tab = idx;
        scroll = 0;
        java.util.Arrays.fill(lastRequest, 0);
        rebuildWidgets();
    }

    @Override
    public boolean isPauseScreen() { return false; }

    @Override
    public void tick() {
        InspectorModel m = model();
        if (pinBox != null) pinBox.tick();
        if (m.state() != InspectorModel.State.READY) return;
        long now = System.currentTimeMillis();
        switch (TABS[tab]) {
            case "overview", "memory" -> every(1, now, tier == 0 ? 5000 : 30_000, () -> m.requestHistory(tier));
            case "mods" -> every(2, now, 2000, () -> m.request("mods", null));
            case "pins" -> every(4, now, 15_000, () -> m.request("pins", null));
            case "addons" -> {
                every(5, now, 30_000, () -> m.request("addons", null));
                every(6, now, 5000, () -> m.request("domains", null));
            }
            case "drops" -> every(7, now, 5000, () -> m.request("spikes", null));
            default -> { }
        }
    }

    private void every(int slot, long now, long periodMs, Runnable r) {
        if (now - lastRequest[slot] >= periodMs) {
            lastRequest[slot] = now;
            r.run();
        }
    }

    @Override
    public boolean mouseScrolled(double x, double y, double delta) {
        scroll = Math.max(0, scroll - (int) Math.signum(delta) * 3);
        return true;
    }

    @Override
    public boolean mouseClicked(double x, double y, int button) {
        if (super.mouseClicked(x, y, button)) return true;
        for (Object[] row : clickRows) {
            if (((Layout.Rect) row[0]).contains(x, y)) {
                ((Runnable) row[1]).run();
                return true;
            }
        }
        return false;
    }

    // ------------------------------------------------------------------ render

    @Override
    public void render(GuiGraphics g, int mx, int my, float pt) {
        g.fill(0, 0, this.width, this.height, 0xE00A0C10);   // opaque backdrop: the world (and the overlay lines) must not show through
        clickRows.clear();
        g.fill(content.x() - 2, content.y() - 2, content.right() + 2, content.bottom() + 2, PANEL);
        InspectorModel m = model();
        if (m.state() != InspectorModel.State.READY) {
            renderState(g, m);
        } else {
            switch (TABS[tab]) {
                case "overview" -> overview(g, m);
                case "dims" -> dims(g, m);
                case "mods" -> mods(g, m, mx, my);
                case "memory" -> memory(g, m);
                case "pins" -> pins(g, m);
                case "addons" -> addons(g, m);
                case "drops" -> drops(g, m);
                default -> { }
            }
        }
        statusBar(g, m);
        super.render(g, mx, my, pt);
    }

    private void renderState(GuiGraphics g, InspectorModel m) {
        int y = content.y() + 10;
        g.drawCenteredString(font, ClientInspector.stateText(m.state()), width / 2, y, HEAD);
        y += lineH * 2;
        for (String k : new String[] {"nestworld_inspector.help.1", "nestworld_inspector.help.2", "nestworld_inspector.help.3"}) {
            g.drawCenteredString(font, Component.translatable(k), width / 2, y, GRAY);
            y += lineH;
        }
    }

    private void statusBar(GuiGraphics g, InspectorModel m) {
        long now = System.currentTimeMillis();
        int y = height - Layout.MARGIN - lineH + 2;
        String left = Component.translatable("nestworld_inspector.status", Component.translatable("nestworld_inspector.short."
                + m.state().name().toLowerCase()), m.op(), m.core().isEmpty() ? "-" : m.core(), m.protocol()).getString();
        String err = m.lastError(now);
        String msg = !err.isEmpty() ? err : m.lastResult();
        int half = (width - 2 * Layout.MARGIN) / 2;
        left = fit(left, msg.isEmpty() ? width - 2 * Layout.MARGIN : half - 4);
        g.drawString(font, left, Layout.MARGIN, y, GRAY, false);
        if (!msg.isEmpty()) {
            int c = !err.isEmpty() ? BAD : m.lastResultOk() ? GOOD : BAD;
            String shown = fit(msg, half);
            g.drawString(font, shown, width - Layout.MARGIN - font.width(shown), y, c, false);
        }
    }

    /** {@code s} cut to {@code px} pixels with an ellipsis. */
    String fit(String s, int px) {
        if (font.width(s) <= px) return s;
        return font.plainSubstrByWidth(s, Math.max(0, px - font.width("…"))) + "…";
    }

    /** One table row: each value clipped to its column; columns start at x and have the given pixel widths. */
    private int cells(GuiGraphics g, int x, int y, int[] widths, int color, String... vals) {
        int cx = x;
        for (int i = 0; i < vals.length && i < widths.length; i++) {
            g.drawString(font, fit(vals[i], widths[i] - 4), cx, y, color, false);
            cx += widths[i];
        }
        return y + lineH;
    }

    /** Column widths as fractions of {@code total}. */
    static int[] cols(int total, double... f) {
        int[] w = new int[f.length];
        for (int i = 0; i < f.length; i++) w[i] = (int) (total * f[i]);
        return w;
    }

    private int text(GuiGraphics g, Component c, int x, int y, int color) {
        g.drawString(font, c, x, y, color, false);
        return y + lineH;
    }

    /** A region that was never split spans the whole (practically unbounded) dimension: say so instead of raw limits. */
    private static boolean unbounded(Views.Region r) {
        return (long) r.maxCX() - r.minCX() > 100_000L || (long) r.maxCZ() - r.minCZ() > 100_000L;
    }

    private String regionBounds(Views.Region r) {
        if (unbounded(r)) return tr("dims.whole_dim");
        return r.minCX() + ".." + r.maxCX() + ", " + r.minCZ() + ".." + r.maxCZ();
    }

    private String regionSize(Views.Region r) {
        return unbounded(r) ? "—" : String.valueOf(r.chunks());
    }

    private int text(GuiGraphics g, String s, int x, int y, int color) {
        g.drawString(font, s, x, y, color, false);
        return y + lineH;
    }

    // ------------------------------------------------------------------ overview

    private void overview(GuiGraphics g, InspectorModel m) {
        Views.Overview o = m.overview();
        List<Layout.Rect> cols = Layout.columns(content, 2, 8);
        Layout.Rect l = cols.get(0), r = cols.get(1);
        int x = l.x() + 2, y = l.y() + 2;
        if (o == null) {
            text(g, Component.translatable("nestworld_inspector.waiting_data"), x, y, GRAY);
            return;
        }
        int lw = l.w() - 6;
        y = text(g, fit(Component.translatable("nestworld_inspector.ov.tps", Fmt.f1(o.tps()), Fmt.f1(o.mspt()), Fmt.f1(o.msptMax()))
                .getString(), lw), x, y, GraphMath.loadColor(o.mspt()));
        if (o.kpi() != null) {
            y = text(g, fit(Component.translatable("nestworld_inspector.ov.kpi", Fmt.f2(o.kpi().serialMs()), Fmt.f2(o.kpi().parallelMs()),
                    Fmt.pct(o.kpi().fraction())).getString(), lw), x, y, WHITE);
        }
        y = text(g, fit(Component.translatable("nestworld_inspector.ov.heap", Fmt.mb(o.heap().usedMb()), Fmt.mb(o.heap().maxMb()),
                Fmt.mb(o.heap().afterGcMb())).getString(), lw), x, y, WHITE);
        y = text(g, fit(Component.translatable("nestworld_inspector.ov.misc", Fmt.duration(o.uptimeS()), o.longTicks10m(),
                o.players().size()).getString(), lw), x, y, GRAY);
        Views.History h = m.history(tier);
        int avail = l.bottom() - y - 3 * lineH;
        int tpsH = Math.max(24, Math.min(48, avail / 4));           // TPS is a flat line most of the time: keep it small
        int gh = Math.max(30, avail - tpsH - 4);
        graph(g, h == null ? new float[0] : h.get("mspt"), h == null ? new float[0] : h.get("msptMax"), x, y + lineH, l.w() - 6, gh,
                50f, Component.translatable("nestworld_inspector.graph.mspt"), true);
        graph(g, h == null ? new float[0] : h.get("tps"), null, x, y + 2 * lineH + gh + 4, l.w() - 6, tpsH, 20f,
                Component.translatable("nestworld_inspector.graph.tps"), false);
        // right: alerts + players
        int ry = r.y() + 20;
        ry = text(g, fit(Component.translatable("nestworld_inspector.ov.alerts", o.alerts().size()).getString(), r.w() - 4), r.x(), ry, HEAD);
        if (o.alerts().isEmpty()) ry = text(g, Component.translatable("nestworld_inspector.ov.no_alerts"), r.x() + 4, ry, GOOD);
        for (Views.Alert a : o.alerts()) {
            for (var line : font.split(ClientInspector.alertText(a), r.w() - 8)) {
                g.drawString(font, line, r.x() + 4, ry, BAD, false);
                ry += lineH;
            }
        }
        ry += 4;
        ry = text(g, fit(Component.translatable("nestworld_inspector.ov.players", o.players().size()).getString(), r.w() - 4), r.x(), ry, HEAD);
        int rows = Math.max(1, (r.bottom() - ry) / lineH);
        int first = Layout.clampScroll(scroll, o.players().size(), rows);
        for (int i = first; i < o.players().size() && ry < r.bottom() - lineH; i++) {
            Views.Player p = o.players().get(i);
            String reg = p.region() == Integer.MIN_VALUE ? "-" : "#" + p.region();
            ry = text(g, fit(p.name() + "  " + Fmt.dim(p.dim()) + "  " + p.x() + " " + p.y() + " " + p.z() + "  " + reg, r.w() - 8),
                    r.x() + 4, ry, WHITE);
        }
    }

    /**
     * History graph. Tick-time style ({@code loadColors}): bars of the mean coloured by load, the per-column maximum as a
     * dim band above the bar, the axis scaled to the data (so a 2 ms server is not a flat line under a 50 ms axis); the
     * dashed budget line is drawn only when it is inside the axis. Line style (TPS, memory): a 2 px line over a faint
     * fill, axis fixed at 0..budget.
     */
    private void graph(GuiGraphics g, float[] v, float[] maxV, int x, int y, int w, int h, float budget, Component title, boolean loadColors) {
        g.fill(x, y, x + w, y + h, 0xFF05070A);
        g.fill(x, y + h - 1, x + w, y + h, 0xFF2A2F38);
        float peak = GraphMath.max(maxV != null && maxV.length > 0 ? maxV : v);
        float top = loadColors ? GraphMath.niceMax(peak, 5f) : budget;
        float[][] cols = GraphMath.columns(v, w);
        float[][] mcols = maxV == null ? null : GraphMath.columns(maxV, w);
        int prevY = -1;
        for (int i = 0; i < w; i++) {
            float mean = cols[2][i];
            if (Float.isNaN(mean)) { prevY = -1; continue; }
            int yy = GraphMath.y(mean, top, h);
            if (loadColors) {
                int col = GraphMath.loadColor(mean);
                if (mcols != null && !Float.isNaN(mcols[1][i])) {
                    int my = GraphMath.y(mcols[1][i], top, h);
                    if (my < yy) g.fill(x + i, y + my, x + i + 1, y + yy, (GraphMath.loadColor(mcols[1][i]) & 0x00FFFFFF) | 0x50000000);
                }
                g.fill(x + i, y + yy, x + i + 1, y + h, col);
            } else {
                g.fill(x + i, y + yy, x + i + 1, y + h, 0x3055AAFF);
                int from = prevY < 0 ? yy : Math.min(prevY, yy), to = prevY < 0 ? yy : Math.max(prevY, yy);
                g.fill(x + i, y + from, x + i + 1, y + Math.min(h, to + 2), 0xFF55AAFF);
                prevY = yy;
            }
        }
        if (budget <= top && loadColors) {
            int by = y + GraphMath.y(budget, top, h);
            for (int i = 0; i < w; i += 4) g.fill(x + i, by, x + i + 2, by + 1, 0xC0FFFFFF);
        }
        g.drawString(font, fit(title.getString() + "  0–" + Fmt.f1(top), w - 4), x + 2, y + 2, WHITE, true);
        String span = Component.translatable("nestworld_inspector.tier." + new String[] {"10m", "2h", "24h"}[tier]).getString();
        g.drawString(font, span, x + w - font.width(span) - 2, y + h - lineH, GRAY, true);
    }

    // ------------------------------------------------------------------ dimensions & regions

    private void dims(GuiGraphics g, InspectorModel m) {
        Views.Overview o = m.overview();
        int x = content.x() + 2, y = content.y() + 2;
        if (o == null) {
            text(g, Component.translatable("nestworld_inspector.waiting_data"), x, y, GRAY);
            return;
        }
        int[] dw = cols(content.w() - 4, 0.40, 0.15, 0.12, 0.13, 0.20);
        y = cells(g, x, y, dw, HEAD, tr("dims.col.dim"), tr("dims.col.ms"), tr("dims.col.players"), tr("dims.col.chunks"),
                tr("dims.col.regions"));
        for (Views.Dim d : o.dims()) {
            boolean sel = d.id().equals(selectedDim);
            Layout.Rect row = new Layout.Rect(content.x(), y - 1, content.w(), lineH);
            if (sel) g.fill(row.x(), row.y(), row.right(), row.bottom(), 0x40FFFFFF);
            y = cells(g, x, y, dw, GraphMath.loadColor(d.ms()), d.id(), Fmt.f2(d.ms()), String.valueOf(d.players()),
                    String.valueOf(d.chunks()), d.managed() ? d.regions() + " / " + d.freeRunning() : tr("dims.main_only"));
            final String id = d.id();
            clickRows.add(new Object[] {row, (Runnable) () -> { selectedDim = id; selectedRegion = Integer.MIN_VALUE; scroll = 0; }});
            if (y > content.y() + content.h() / 3) break;
        }
        y += 4;
        Views.Dim sd = null;
        for (Views.Dim d : o.dims()) if (d.id().equals(selectedDim)) sd = d;
        if (sd != null && !sd.phases().isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sd.phases().entrySet().stream().sorted((a, b) -> Float.compare(b.getValue(), a.getValue())).limit(6)
                    .forEach(e -> sb.append(e.getKey()).append(' ').append(Fmt.f2(e.getValue())).append("  "));
            y = text(g, Component.translatable("nestworld_inspector.dims.phases", Fmt.dim(sd.id())), x, y, HEAD);
            y = text(g, fit(sb.toString(), content.w() - 8), x + 4, y, WHITE);
        }
        Views.DimRegions dr = null;
        for (Views.DimRegions d : m.regions()) if (d.id().equals(selectedDim)) dr = d;
        if (dr == null) {
            text(g, Component.translatable("nestworld_inspector.dims.not_managed"), x, y, GRAY);
            return;
        }
        List<Views.Region> rs = new ArrayList<>(dr.regions());
        rs.sort(Comparator.comparingDouble(rr -> -rr.ms()));
        y = text(g, Component.translatable("nestworld_inspector.dims.regions", rs.size(), dr.band()), x, y, HEAD);
        int[] rw = cols(content.w() - 14, 0.10, 0.32, 0.12, 0.14, 0.18, 0.14);
        y = cells(g, x + 10, y, rw, GRAY, "id", tr("dims.col.bounds"), tr("dims.col.chunks"), tr("dims.col.ms"), tr("dims.col.mode"),
                tr("dims.col.entities"));
        int detailH = selectedRegion == Integer.MIN_VALUE ? 0 : 3 * lineH;
        int rows = Math.max(1, (content.bottom() - y - detailH) / lineH);
        int first = Layout.clampScroll(scroll, rs.size(), rows);
        Views.Region sel = null;
        for (int i = first; i < rs.size() && y < content.bottom() - detailH - lineH + 2; i++) {
            Views.Region r = rs.get(i);
            Layout.Rect row = new Layout.Rect(content.x(), y - 1, content.w(), lineH);
            if (r.id() == selectedRegion) { g.fill(row.x(), row.y(), row.right(), row.bottom(), 0x40FFFFFF); sel = r; }
            g.fill(x, y, x + 6, y + 7, GraphMath.regionColor(r.id()));
            y = cells(g, x + 10, y, rw, GraphMath.loadColor(r.ms()), "#" + r.id(), regionBounds(r), regionSize(r), Fmt.f2(r.ms()), tr(r.freeRunning() ? "free" : "barrier"),
                    String.valueOf(r.entities()));
            final int id = r.id();
            clickRows.add(new Object[] {row, (Runnable) () -> selectedRegion = id});
        }
        if (sel == null) for (Views.Region r : rs) if (r.id() == selectedRegion) sel = r;
        if (sel != null) {
            int dy = content.bottom() - detailH + 2;
            dy = text(g, Component.translatable("nestworld_inspector.dims.detail", sel.id(), sel.minCX() << 4, sel.minCZ() << 4,
                    (sel.maxCX() << 4) + 15, (sel.maxCZ() << 4) + 15), x, dy, HEAD);
            if (m.op() >= 2 && "minecraft:overworld".equals(selectedDim)) {
                Layout.Rect btn = new Layout.Rect(x, dy - 1, font.width(Component.translatable("nestworld_inspector.goto")) + 8, lineH);
                g.fill(btn.x(), btn.y(), btn.right(), btn.bottom(), 0x80406080);
                text(g, Component.translatable("nestworld_inspector.goto"), x + 4, dy, WHITE);
                final int id = sel.id();
                clickRows.add(new Object[] {btn, (Runnable) () -> command("nestworld goto region " + id)});
            }
        }
    }

    private void command(String cmd) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player != null && mc.player.connection != null) {
            mc.player.connection.sendCommand(cmd);
            onClose();
        }
    }

    // ------------------------------------------------------------------ mods

    private void mods(GuiGraphics g, InspectorModel m, int mx, int my) {
        Views.Mods d = m.mods();
        int x = content.x() + 2, y = content.y() + 2;
        if (d == null) {
            text(g, Component.translatable("nestworld_inspector.waiting_data"), x, y, GRAY);
            return;
        }
        if (d.warming()) {
            y = text(g, Component.translatable("nestworld_inspector.mods.warming"), x, y, GRAY);
        } else {
            y = text(g, Component.translatable("nestworld_inspector.mods.window", d.seconds(), Fmt.f1(d.mainTickMs())), x, y, HEAD);
        }
        List<Layout.Rect> cols = Layout.columns(new Layout.Rect(content.x(), y, content.w(), content.bottom() - y), 3, 8);
        rowsColumn(g, cols.get(0), Component.translatable("nestworld_inspector.mods.main_mod"), d.mainMods(), true);
        rowsColumn(g, cols.get(1), Component.translatable("nestworld_inspector.mods.main_type"), d.mainTypes(), true);
        Layout.Rect c = cols.get(2);
        int cy = text(g, fit(tr("mods.hot"), c.w() - 2), c.x(), c.y(), HEAD);
        for (Views.Hot h : d.hot()) {
            if (cy > c.y() + c.h() / 2) break;
            String s = Fmt.dim(h.dim()) + " " + h.cx() + "," + h.cz() + "  " + Fmt.f1(h.ms()) + " ms";
            boolean canTp = m.op() >= 2 && "minecraft:overworld".equals(h.dim());
            String tp = tr("goto_short");
            cy = text(g, fit(s, c.w() - 4 - (canTp ? font.width(tp) + 8 : 0)), c.x() + 2, cy, WHITE);
            if (canTp) {
                Layout.Rect btn = new Layout.Rect(c.right() - font.width(tp) - 6, cy - lineH - 1, font.width(tp) + 6, lineH);
                g.fill(btn.x(), btn.y(), btn.right(), btn.bottom(), 0x80406080);
                g.drawString(font, tp, btn.x() + 3, btn.y() + 1, WHITE, false);
                clickRows.add(new Object[] {btn, (Runnable) () -> command("nestworld goto chunk " + h.cx() + " " + h.cz())});
            }
        }
        cy += 4;
        cy = text(g, fit(tr("mods.all"), c.w() - 2), c.x(), cy, HEAD);
        List<Views.Row> all = new ArrayList<>();
        for (Views.Row r : d.allBlockEntity()) all.add(new Views.Row(r.key() + " (" + tr("pins.kind.be") + ")", r.ms(), r.share(), r.count()));
        for (Views.Row r : d.allEntity()) all.add(new Views.Row(r.key() + " (" + tr("pins.kind.entity") + ")", r.ms(), r.share(), r.count()));
        all.sort(Comparator.comparingDouble(r -> -r.ms()));
        for (Views.Row r : all) {
            if (cy > c.bottom() - lineH) break;
            cy = text(g, fit(r.key() + "  " + Fmt.f1(r.ms() / 1000f) + " s", c.w() - 4), c.x() + 2, cy, GRAY);
        }
    }

    private void rowsColumn(GuiGraphics g, Layout.Rect c, Component title, List<Views.Row> rows, boolean share) {
        int y = text(g, fit(title.getString(), c.w() - 2), c.x(), c.y(), HEAD);
        if (rows.isEmpty()) y = text(g, fit(tr("mods.none"), c.w() - 4), c.x() + 2, y, GRAY);
        float maxMs = 0;
        for (Views.Row r : rows) maxMs = Math.max(maxMs, r.ms());
        int n = Math.max(1, (c.bottom() - y) / lineH);
        int first = Layout.clampScroll(scroll, rows.size(), n);
        for (int i = first; i < rows.size() && y < c.bottom() - lineH + 2; i++) {
            Views.Row r = rows.get(i);
            int bar = maxMs <= 0 ? 0 : (int) (r.ms() / maxMs * (c.w() - 4));
            g.fill(c.x(), y - 1, c.x() + bar, y + lineH - 2, 0x40FF8844);
            String val = share ? Fmt.pct(r.share()) + "  " + Fmt.f1(r.ms()) + " ms" : Fmt.f1(r.ms()) + " ms";
            g.drawString(font, fit(r.key(), c.w() - font.width(val) - 8), c.x() + 2, y, WHITE, false);
            g.drawString(font, val, c.right() - font.width(val) - 2, y, WHITE, false);
            y += lineH;
        }
    }

    // ------------------------------------------------------------------ memory

    private void memory(GuiGraphics g, InspectorModel m) {
        Views.Overview o = m.overview();
        int x = content.x() + 2, y = content.y() + 2;
        if (o != null) {
            y = text(g, Component.translatable("nestworld_inspector.mem.now", Fmt.mb(o.heap().usedMb()), Fmt.mb(o.heap().committedMb()),
                    Fmt.mb(o.heap().maxMb()), Fmt.mb(o.heap().afterGcMb())), x, y, WHITE);
            y = text(g, Component.translatable("nestworld_inspector.mem.gc", o.heap().gcCount(), o.heap().oldGcCount(),
                    Fmt.f1(o.heap().gcPauseMsTotal() / 1000f)), x, y, GRAY);
        }
        Views.History h = m.history(tier);
        float max = o == null ? 0 : o.heap().maxMb();
        int gh = Math.max(30, (content.bottom() - y - 2 * lineH) / 2);
        graph(g, h == null ? new float[0] : h.get("heapAfterGcMb"), null, x, y + lineH, content.w() - 6, gh, max > 0 ? max : 1024,
                Component.translatable("nestworld_inspector.graph.after_gc"), false);
        graph(g, h == null ? new float[0] : h.get("heapUsedMb"), null, x, y + lineH + gh + 4, content.w() - 6, gh, max > 0 ? max : 1024,
                Component.translatable("nestworld_inspector.graph.heap_used"), false);
    }

    // ------------------------------------------------------------------ pins

    private void pins(GuiGraphics g, InspectorModel m) {
        Views.Pins p = m.pins();
        int x = content.x() + 2, y = content.y() + 2;
        y = text(g, fit(Component.translatable(m.canWrite() ? "nestworld_inspector.pins.can_write" : "nestworld_inspector.pins.read_only",
                m.needChange()).getString(), content.w() - 80), x, y, m.canWrite() ? GOOD : GRAY);
        if (p == null) {
            text(g, Component.translatable("nestworld_inspector.waiting_data"), x, y, GRAY);
            return;
        }
        if (!p.error().isEmpty()) y = text(g, p.error(), x, y, BAD);
        List<Object[]> rows = new ArrayList<>();   // {kind, Pin}
        for (Views.Pin pin : p.mods()) rows.add(new Object[] {"mod", pin});
        for (Views.Pin pin : p.blockEntities()) rows.add(new Object[] {"be", pin});
        for (Views.Pin pin : p.entities()) rows.add(new Object[] {"entity", pin});
        y = text(g, fit(Component.translatable("nestworld_inspector.pins.header", p.mods().size(), p.blockEntities().size(),
                p.entities().size(), p.positionPins()).getString(), content.w() - 4), x, y, HEAD);
        int[] pw = cols(content.w() - 70, 0.12, 0.40, 0.18, 0.30);
        y = cells(g, x, y, pw, GRAY, tr("pins.col.kind"), tr("pins.col.id"), tr("pins.col.origin"), tr("pins.col.why"));
        int bottom = content.bottom() - (m.canWrite() ? 22 : 0);
        int n = Math.max(1, (bottom - y) / lineH);
        int first = Layout.clampScroll(scroll, rows.size(), n);
        for (int i = first; i < rows.size() && y < bottom - lineH + 2; i++) {
            String kind = (String) rows.get(i)[0];
            Views.Pin pin = (Views.Pin) rows.get(i)[1];
            String why = !pin.session().isEmpty() ? pin.session() : pin.auto().isEmpty() ? "" : "auto: " + pin.auto();
            cells(g, x, y, pw, pin.origin().contains("session") ? 0xFF88CCFF : WHITE, tr("pins.kind." + kind), pin.id(), pin.origin(), why);
            if (m.canWrite() && pin.inspectorOwned()) {
                String rm = Component.translatable("nestworld_inspector.pins.remove").getString();
                Layout.Rect btn = new Layout.Rect(content.right() - font.width(rm) - 8, y - 1, font.width(rm) + 6, lineH);
                g.fill(btn.x(), btn.y(), btn.right(), btn.bottom(), 0x80804040);
                g.drawString(font, rm, btn.x() + 3, btn.y() + 1, WHITE, false);
                final String id = pin.id();
                clickRows.add(new Object[] {btn, (Runnable) () -> m.pinSession(id, false)});
            }
            y += lineH;
        }
    }

    // ------------------------------------------------------------------ addons (+ execution domains)

    private void addons(GuiGraphics g, InspectorModel m) {
        List<String> lines = new ArrayList<>();
        lines.add("§e" + Component.translatable("nestworld_inspector.addons.domains").getString());
        for (String s : m.domains()) lines.add("  " + s);
        CompoundTag a = m.addons();
        if (a == null) {
            lines.add(Component.translatable("nestworld_inspector.waiting_data").getString());
        } else {
            CompoundTag sec = a.getCompound("sections");
            List<String> ids = new ArrayList<>(sec.getAllKeys());
            java.util.Collections.sort(ids);
            lines.add("§e" + Component.translatable("nestworld_inspector.addons.sections", ids.size(), a.getInt("hidden"),
                    Fmt.f1(a.getFloat("tookMs"))).getString());
            if (ids.isEmpty()) lines.add("  " + Component.translatable("nestworld_inspector.addons.none").getString());
            for (String id : ids) {
                lines.add("§b" + id);
                for (String l : NbtText.lines(sec.getCompound(id), 200)) lines.add("  " + l);
            }
        }
        int x = content.x() + 2, y = content.y() + 20;
        int n = Math.max(1, (content.bottom() - y) / lineH);
        int first = Layout.clampScroll(scroll, lines.size(), n);
        for (int i = first; i < lines.size() && y < content.bottom() - lineH + 2; i++) {
            y = text(g, fit(lines.get(i), content.w() - 4), x, y, WHITE);
        }
    }

    // ------------------------------------------------------------------ why it dropped

    private void drops(GuiGraphics g, InspectorModel m) {
        Views.Spikes s = m.spikes();
        int x = content.x() + 2, y = content.y() + 2;
        if (s == null) {
            text(g, Component.translatable("nestworld_inspector.waiting_data"), x, y, GRAY);
            return;
        }
        y = text(g, Component.translatable("nestworld_inspector.drops.header", s.thresholdMs(), s.ticks().size()), x, y, HEAD);
        if (s.ticks().isEmpty()) {
            text(g, Component.translatable("nestworld_inspector.drops.none"), x, y, GOOD);
            return;
        }
        int n = Math.max(1, (content.bottom() - y) / (2 * lineH));
        int first = Layout.clampScroll(scroll, s.ticks().size(), n);
        for (int i = first; i < s.ticks().size() && y < content.bottom() - 2 * lineH + 2; i++) {
            Views.LongTick t = s.ticks().get(i);
            y = text(g, HMS.format(Instant.ofEpochMilli(t.time())) + "  " + Component.translatable("nestworld_inspector.drops.tick",
                    t.tick(), Fmt.f1(t.ms())).getString(), x, y, GraphMath.loadColor(t.ms()));
            List<String> why = new ArrayList<>();
            if (!t.gc().isEmpty()) why.add(Component.translatable("nestworld_inspector.drops.gc", t.gc(), t.gcMs()).getString());
            if (!t.dim().isEmpty()) {
                why.add(Component.translatable("nestworld_inspector.drops.phase", Fmt.dim(t.dim()), t.phase(), Fmt.f1(t.phaseMs())).getString());
            }
            if (!t.top().isEmpty()) why.add(Component.translatable("nestworld_inspector.drops.top", t.top(), t.topMs()).getString());
            if (why.isEmpty()) why.add(Component.translatable("nestworld_inspector.drops.unknown").getString());
            y = text(g, fit("   " + String.join("; ", why), content.w() - 4), x, y, GRAY);
        }
    }
}
