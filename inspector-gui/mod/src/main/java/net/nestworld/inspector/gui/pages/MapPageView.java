package net.nestworld.inspector.gui.pages;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import net.nestworld.inspector.gui.Host;
import net.nestworld.inspector.gui.Hub;
import net.nestworld.inspector.gui.Tab;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.gui.logic.Bounds;
import net.nestworld.inspector.gui.logic.Heat;
import net.nestworld.inspector.gui.logic.Names;
import net.nestworld.inspector.gui.logic.Place;
import net.nestworld.inspector.gui.logic.Terrain;
import net.nestworld.inspector.gui.logic.View;
import net.nestworld.inspector.gui.ui.Flow;
import net.nestworld.inspector.gui.ui.Icon;
import net.nestworld.inspector.gui.ui.Keys;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Scroll;
import net.nestworld.inspector.gui.ui.Theme;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.model.Availability;
import net.nestworld.inspector.sdk.model.DimensionInfo;
import net.nestworld.inspector.sdk.model.Measure;
import net.nestworld.inspector.sdk.model.RegionId;
import net.nestworld.inspector.sdk.model.RegionSummary;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.world.MapCell;
import net.nestworld.inspector.sdk.world.MapLayer;
import net.nestworld.inspector.sdk.world.MapPage;
import net.nestworld.inspector.sdk.world.MapQuery;
import net.nestworld.inspector.sdk.world.RegionOutline;
import net.nestworld.inspector.sdk.world.WorldObject;
import net.nestworld.inspector.sdk.world.WorldObjectRef;

/** The world from above, coloured by load. Everything under the mouse comes from cells already here. */
public final class MapPageView extends ObjectView {
    private static final List<MapLayer> LAYERS = List.of(MapLayer.DURATION, MapLayer.MACHINES, MapLayer.ENTITIES, MapLayer.LOAD_STATUS, MapLayer.FORCED,
            MapLayer.GROUPS, MapLayer.CPU_TIME, MapLayer.BLOCK_UPDATES, MapLayer.REDSTONE, MapLayer.CROSS_REGION_DEPS);
    private static final int STILL = 140, PAGES = 8, TOP = 12;
    private final View view = new View();
    private final Scroll side = new Scroll();
    private final Set<MapLayer> absent = EnumSet.noneOf(MapLayer.class);
    private String dimension;
    private MapLayer layer = MapLayer.DURATION;
    private Sheet sheet, older;
    private MapQuery asked;
    private long movedAt;
    private Bounds fit;
    // the drag in progress
    private boolean held, moved;
    private double fromX, fromY, lastX, lastY;
    // what was chosen on the map
    private boolean picked, follow;
    private int pickX, pickZ;
    private Place spot;
    private WorldObjectRef open;
    // the busiest cells in sight, worked out only when something changed
    private List<MapCell> top = List.of();
    private double largest;
    private Object topFor;
    // the coloured cells as x, y, width, height, colour inside the map: worked out again only when the view or the numbers changed
    private int[] quads = new int[5 * 512];
    private int filled;
    private Object quadsFor;

    public MapPageView(Hub hub) { super(hub); }

    @Override
    public void rest() {
        sheet = older = null;
        asked = null;
    }

    @Override
    public void reset() {
        dimension = null;
        sheet = older = null;
        asked = null;
        absent.clear();
        unpick();
    }

    private void unpick() {
        picked = follow = false;
        spot = null;
        open = null;
        side.to(0);
    }

    @Override
    public void show(Object target) {
        if (target instanceof Place p) {
            dimension = p.dimension();
            view.to(p.blockX(), p.blockZ());
            view.near();
            pick(p.blockX(), p.blockZ());
            if (!p.chunk()) spot = p;
        } else if (target instanceof RegionSummary s) {
            dimension = s.dimension();
            if (!Bounds.of(s).whole()) { fit = Bounds.of(s).near(); pick(fit.middleX(), fit.middleZ()); }
        } else if (target instanceof WorldObjectRef o) {
            unpick();
            open = o;
            follow = true;
        }
        movedAt = 0;
    }

    @Override
    public boolean back() {
        if (open != null && picked) { open = null; return true; }
        if (!picked && open == null) return false;
        unpick();
        return true;
    }

    private void pick(int x, int z) {
        unpick();
        picked = true;
        pickX = x;
        pickZ = z;
    }

    private void start() {
        Host.Here me = session().isDemo() ? null : hub.host.here();
        if (me != null) {
            dimension = me.dimension();
            view.to(me.x(), me.z());
            view.near();
            return;
        }
        var o = session().overview();
        dimension = o.has() && !o.value().dimensions().isEmpty() ? o.value().dimensions().get(0).id() : "minecraft:overworld";
        view.to(0, 0);
    }

    // ------------------------------------------------------------------ the page

    @Override
    public void draw(Rect r) {
        if (dimension == null) start();
        Flow f = Hub.controls(title(r, t("tab.map")));
        List<String> dims = new ArrayList<>();
        var o = session().overview();
        if (o.has()) for (DimensionInfo d : o.value().dimensions()) dims.add(d.id());
        if (!dims.contains(dimension)) dims.add(dimension);
        String d = ui.select(f.take(110), t("reg.dimension"), dims, dimension, Names::dim);
        if (!d.equals(dimension)) { dimension = d; unpick(); movedAt = 0; }
        MapLayer l = ui.select(f.take(150), t("map.layer"), LAYERS, layer, k -> absent.contains(k) ? t("map.layer.absent", name(k)) : name(k));
        if (l != layer) { layer = l; movedAt = 0; }
        if (ui.iconButton(f.take(16), Icon.MINUS, t("map.out"), view.canZoom(-1))) zoom(-1, -1, -1);
        if (ui.iconButton(f.take(16), Icon.PLUS, t("map.in"), view.canZoom(1))) zoom(1, -1, -1);
        Host.Here me = session().isDemo() ? null : hub.host.here();
        if (me != null) {
            String s = t("map.me");
            if (ui.button(f.take(ui.buttonWidth(Icon.TARGET, s)), Icon.TARGET, s, Ui.Look.QUIET, true, false)) {
                dimension = me.dimension();
                view.to(me.x(), me.z());
                unpick();
            }
        }
        Terrain ground = session().isDemo() ? null : hub.host.terrain();
        if (ground != null) {
            boolean on = !"off".equals(hub.host.pref("map.ground", "on"));
            boolean now = ui.toggle(f.take(ui.width(t("map.ground")) + 28), t("map.ground"), on, true);
            if (now != on) hub.host.keep("map.ground", now ? "on" : "off");
            if (!now) ground = null;
        }
        Rect body = r.dropTop(f.bottom() - r.y() + 6);
        Two t = two(body, picked || open != null, 230);
        if (t.list() != null) map(t.list(), ground, me);
        if (t.detail() != null) {
            Rect k = backTo(t, this::unpick);
            if (open != null) thing(k); else if (picked) place(k); else busiest(k);
        }
    }

    private String name(MapLayer l) { return t("map.layer." + l.name()); }

    private void zoom(int by, double px, double pz) {
        if (view.zoom(by, px, pz)) movedAt = ui.now();
    }

    private void map(Rect r, Terrain ground, Host.Here me) {
        Rect m = r.dropFoot(17).inset(1);
        ui.outline(m.inset(-1), Theme.EDGE);
        ui.fill(m, Theme.WELL);
        view.size(m.w(), m.h());
        if (fit != null) {
            view.fit(fit.minX() * 16, fit.minZ() * 16, fit.maxX() * 16 + 15, fit.maxZ() * 16 + 15);
            fit = null;
        }
        control(m);
        Live<MapPage> first = ask();
        rank();
        Heat heat = Heat.of(layer, largest);
        ui.clip(m);
        if (ground != null) ground(m, ground);
        Sheet s = sheet.empty() && older != null ? older : sheet;
        if (first.failed() && sheet.empty()) s = sheet;
        cells(m, s, heat, ground != null);
        outlines(m, sheet.regions.isEmpty() && older != null && !first.failed() ? older : sheet);
        marks(m, me);
        ui.unclip();
        if (sheet.empty() && (first.failed() || older == null)) {
            if (ground != null) why(new Rect(m.x() + 8, m.y() + 8, m.w() - 16, 48), first, true);      // the land stays in sight
            else why(new Rect(m.x() + 8, m.y() + 8, m.w() - 16, m.h() - 16), first);
        } else stale(m.inset(4).top(12), first);
        hover(m);
        legend(r.foot(13), sheet.empty() && first.failed() ? null : heat, ground != null);
    }

    // ------------------------------------------------------------------ mouse and keys

    private void control(Rect m) {
        boolean keys = ui.focused("map", m);
        if (ui.dragging(this, m)) {
            double x = ui.mouseX(), y = ui.mouseY();
            if (!held) { held = true; moved = false; fromX = lastX = x; fromY = lastY = y; }
            if (Math.abs(x - fromX) + Math.abs(y - fromY) > 3) moved = true;
            if (moved) { view.drag(x - lastX, y - lastY); movedAt = ui.now(); lastX = x; lastY = y; }
        }
        if (ui.dropped(this)) {
            if (held && !moved) {
                pick(view.blockX(fromX - m.x()), view.blockZ(fromY - m.y()));
                hub.host.click();
            }
            held = false;
        }
        double w = ui.wheelIn(m);
        if (w != 0) zoom(w > 0 ? 1 : -1, ui.mouseX() - m.x(), ui.mouseY() - m.y());
        if (!keys) return;
        int step = 48;
        if (ui.key(Keys.LEFT)) { view.drag(step, 0); movedAt = ui.now(); }
        if (ui.key(Keys.RIGHT)) { view.drag(-step, 0); movedAt = ui.now(); }
        if (ui.key(Keys.UP)) { view.drag(0, step); movedAt = ui.now(); }
        if (ui.key(Keys.DOWN)) { view.drag(0, -step); movedAt = ui.now(); }
        if (ui.key(Keys.EQUAL) || ui.key(Keys.KP_ADD)) zoom(1, m.w() / 2., m.h() / 2.);
        if (ui.key(Keys.MINUS) || ui.key(Keys.KP_SUBTRACT)) zoom(-1, m.w() / 2., m.h() / 2.);
        if (ui.key(Keys.ENTER)) pick((int) Math.floor(view.x()), (int) Math.floor(view.z()));
    }

    // ------------------------------------------------------------------ data

    private Live<MapPage> ask() {
        View.Area a = view.area();
        if (asked == null || !asked.dimension().equals(dimension) || asked.layer() != layer || ui.now() - movedAt > STILL)
            asked = new MapQuery(dimension, a.minX(), a.minZ(), a.maxX(), a.maxZ(), a.zoom(), layer, 10, -1, null, 4096);
        if (sheet == null || !sheet.is(dimension, layer, asked.zoom())) {
            // the old picture stays until the first cells of the new one are here
            older = sheet != null && !sheet.empty() && sheet.dimension.equals(dimension) && sheet.layer == layer ? sheet : null;
            sheet = new Sheet(dimension, layer, asked.zoom());
        }
        Live<MapPage> first = data().stream(new Request.MapArea(asked)), p = first;
        sheet.take(first, true);
        MapQuery q = asked;
        for (int i = 1; i < PAGES && p.has() && p.value().nextCursor() != null; i++) {
            q = q.next(p.value());
            p = data().poll(new Request.MapArea(q), 5000);
            sheet.take(p, false);
        }
        if (first.failed() && first.state() == Availability.UNAVAILABLE) absent.add(layer); else if (first.has()) absent.remove(layer);
        return first;
    }

    private static boolean shown(MapCell c) { return c.status() == MapCell.Status.LOADED || c.status() == MapCell.Status.PARTLY_LOADED; }

    /** The largest values among the cells in sight. */
    private void rank() {
        View.Area a = view.area();
        Object key = List.of(sheet, sheet.version, a);
        if (key.equals(topFor)) return;
        topFor = key;
        int side = 16 << sheet.zoom;
        List<MapCell> l = new ArrayList<>();
        largest = 0;
        for (int z = Math.floorDiv(a.minZ(), side); z <= Math.floorDiv(a.maxZ(), side); z++)
            for (int x = Math.floorDiv(a.minX(), side); x <= Math.floorDiv(a.maxX(), side); x++) {
                MapCell c = sheet.at(x, z);
                if (c == null || !shown(c) || !c.value().isKnown() || c.value().value() <= 0) continue;
                largest = Math.max(largest, c.value().value());
                l.add(c);
            }
        l.sort(java.util.Comparator.comparingDouble((MapCell c) -> -c.value().value()).thenComparingInt(MapCell::cellX).thenComparingInt(MapCell::cellZ));
        top = List.copyOf(l.subList(0, Math.min(TOP, l.size())));
    }

    // ------------------------------------------------------------------ drawing

    private void ground(Rect m, Terrain ground) {
        int step = Math.max(1, (int) Math.round(1 / view.perBlock())), side = Terrain.SIZE * step;
        int x0 = Math.floorDiv(view.blockX(0), side), x1 = Math.floorDiv(view.blockX(m.w()), side);
        int z0 = Math.floorDiv(view.blockZ(0), side), z1 = Math.floorDiv(view.blockZ(m.h()), side);
        for (int z = z0; z <= z1; z++)
            for (int x = x0; x <= x1; x++) {
                String key = ground.tile(dimension, x, z, step);
                if (key == null) continue;
                int px = view.px(x * side), pz = view.pz(z * side);
                ui.canvas().image(key, m.x() + px, m.y() + pz, view.px((x + 1) * side) - px, view.pz((z + 1) * side) - pz);
            }
    }

    private int colour(MapCell c, Heat heat, boolean ground) {
        if (c == null || !shown(c)) return 0;
        if (layer == MapLayer.LOAD_STATUS) return Theme.alpha(Theme.DATA, 36 + 100 * c.loadedChunks() / Math.max(1, c.chunks()));
        if (!c.value().isKnown()) return ground ? 0x22FFFFFF : Theme.RAISED;
        double t = heat.at(c.value().value());
        return ground ? Theme.heatOver(t) : Theme.heat(t);
    }

    private void cells(Rect m, Sheet s, Heat heat, boolean ground) {
        Object key = List.of(s, s.version, heat, ground, view.x(), view.z(), view.perBlock(), m.w(), m.h());
        if (!key.equals(quadsFor)) {
            quadsFor = key;
            filled = 0;
            colour(m, s, heat, ground);
        }
        for (int i = 0; i < filled; i += 5) ui.fill(m.x() + quads[i], m.y() + quads[i + 1], quads[i + 2], quads[i + 3], quads[i + 4]);
    }

    private void quad(int x, int y, int w, int h, int colour) {
        if (filled + 5 > quads.length) quads = java.util.Arrays.copyOf(quads, quads.length * 2);
        quads[filled] = x;
        quads[filled + 1] = y;
        quads[filled + 2] = w;
        quads[filled + 3] = h;
        quads[filled + 4] = colour;
        filled += 5;
    }

    /** Neighbours of one colour become one rectangle where the cells are too small for a gap between them. */
    private void colour(Rect m, Sheet s, Heat heat, boolean ground) {
        int side = 16 << s.zoom;
        int x0 = Math.floorDiv(view.blockX(0), side), x1 = Math.floorDiv(view.blockX(m.w() - 1), side);
        int z0 = Math.floorDiv(view.blockZ(0), side), z1 = Math.floorDiv(view.blockZ(m.h() - 1), side);
        if ((long) (x1 - x0 + 1) * (z1 - z0 + 1) > 40_000) return;                       // an old sheet of another zoom, far too fine
        int gap = !ground && side * view.perBlock() >= 8 ? 1 : 0;
        for (int z = z0; z <= z1; z++) {
            int y = view.pz(z * side), h = view.pz((z + 1) * side) - y - gap, from = x0, col = 0;
            for (int x = x0; x <= x1 + 1; x++) {
                int k = x > x1 ? 0 : colour(s.at(x, z), heat, ground);
                if (gap == 0 && k == col && x <= x1) continue;
                if (col != 0) { int a = view.px(from * side); quad(a, y, view.px(x * side) - a - gap, h, col); }
                from = x;
                col = k;
            }
        }
    }

    private void outlines(Rect m, Sheet s) {
        for (RegionOutline o : s.regions.values()) {
            if (Bounds.of(o).whole()) continue;                                           // never split: it has no border
            int x0 = m.x() + view.px(o.minChunkX() * 16), z0 = m.y() + view.pz(o.minChunkZ() * 16);
            int x1 = m.x() + view.px((o.maxChunkX() + 1) * 16), z1 = m.y() + view.pz((o.maxChunkZ() + 1) * 16);
            if (x1 < m.x() || z1 < m.y() || x0 > m.right() || z0 > m.bottom()) continue;
            int col = Theme.alpha(Theme.INK, 120);
            ui.fill(x0, z0, x1 - x0, 1, col);
            ui.fill(x0, z0, 1, z1 - z0, col);
            ui.fill(x0, z1 - 1, x1 - x0, 1, col);
            ui.fill(x1 - 1, z0, 1, z1 - z0, col);
            boolean slow = o.tps().isKnown() && o.tps().value() < 19;
            String name = "#" + o.regionId() + (slow ? "  " + num.tps(o.tps()) + " TPS" : "");
            int w = ui.width(name) + 7 + (slow ? 11 : 0), x = Math.max(x0, m.x()) + 2, y = Math.max(z0, m.y()) + 2;
            if (x + w > x1 || y + 12 > z1) continue;
            ui.fill(x, y, w, 12, 0xD0101014);
            if (slow) ui.icon(o.tps().value() < 15 ? Icon.BAD : Icon.WARN, x + 3, y + 2, o.tps().value() < 15 ? Theme.RED_TEXT : Theme.AMBER);
            ui.text(name, x + (slow ? 14 : 4), y + 2, Theme.INK);
        }
    }

    private void marks(Rect m, Host.Here me) {
        if (picked) {
            int side = 16 << sheet.zoom, x = Math.floorDiv(pickX, side) * side, z = Math.floorDiv(pickZ, side) * side;
            int px = m.x() + view.px(x), pz = m.y() + view.pz(z);
            Rect k = new Rect(px, pz, m.x() + view.px(x + side) - px, m.y() + view.pz(z + side) - pz);
            ui.outline(k.inset(-1), Theme.INK);
            ui.outline(k.inset(-2), Theme.GROUND);
        }
        Live<WorldObject> l = open == null ? null : data().peek(new Request.ObjectOf(open, 256));
        if (l != null && l.has() && l.value().dimension().equals(dimension)) object(m, l.value());
        if (spot != null) dot(m, spot.x(), spot.z());
        if (me != null && me.dimension().equals(dimension)) {
            int x = m.x() + view.px(me.x()), z = m.y() + view.pz(me.z());
            double a = Math.toRadians(me.yaw());
            for (int i = 3; i <= 7; i++) ui.fill(x + (int) Math.round(-Math.sin(a) * i) - 1, z + (int) Math.round(Math.cos(a) * i) - 1, 2, 2, Theme.INK);
            ui.fill(x - 3, z - 3, 6, 6, Theme.GROUND);
            ui.fill(x - 2, z - 2, 4, 4, Theme.INK);
        }
    }

    private void dot(Rect m, int blockX, int blockZ) {
        int x = m.x() + view.px(blockX + .5), z = m.y() + view.pz(blockZ + .5);
        ui.fill(x - 3, z - 3, 6, 6, Theme.GROUND);
        ui.fill(x - 2, z - 2, 4, 4, Theme.INK);
    }

    private void object(Rect m, WorldObject o) {
        for (int[] b : o.boxes()) {
            if (b.length < 6) continue;
            int x = m.x() + view.px(b[0]), z = m.y() + view.pz(b[2]);
            ui.outline(new Rect(x - 2, z - 2, m.x() + view.px(b[3] + 1) - x + 4, m.y() + view.pz(b[5] + 1) - z + 4), Theme.INK);
        }
        if (o.boxes().isEmpty()) for (int[] b : o.blocks()) if (b.length >= 3) dot(m, b[0], b[2]);
    }

    private String title(MapCell c) {
        int per = 1 << c.zoom();
        if (per == 1) return t("map.chunk", num.whole(c.cellX()), num.whole(c.cellZ()));
        return t("map.chunks", num.whole((long) c.cellX() * per), num.whole((long) c.cellX() * per + per - 1), num.whole((long) c.cellZ() * per), num.whole((long) c.cellZ() * per + per - 1));
    }

    private String value(MapCell c) {
        if (c.value().isKnown()) return layer == MapLayer.FORCED && c.chunks() == 1 ? t(c.value().value() > 0 ? "yes" : "no") : num.measure(count(c.value()));
        return t(layer == MapLayer.DURATION || layer == MapLayer.CPU_TIME ? "map.little" : "map.unmeasured");
    }

    /** "bool" and "enum" are counts of chunks once cells are joined. */
    private static Measure count(Measure m) { return "bool".equals(m.unit()) || "enum".equals(m.unit()) ? Measure.of(m.value(), "count") : m; }

    private void hover(Rect m) {
        if (held || !ui.hot(m)) return;
        int x = view.blockX(ui.mouseX() - m.x()), z = view.blockZ(ui.mouseY() - m.y());
        MapCell c = sheet.atBlock(x, z);
        StringBuilder b = new StringBuilder(t("map.at", num.whole(x), num.whole(z)));
        if (c != null) switch (c.status()) {
            case HIDDEN -> b.append('\n').append(t("map.hidden"));
            case NOT_LOADED -> b.append('\n').append(t("map.unloaded"));
            case UNKNOWN -> b.append('\n').append(t("map.unmeasured"));
            default -> {
                if (layer != MapLayer.LOAD_STATUS) b.append('\n').append(name(layer)).append(": ").append(value(c));
                if (layer != MapLayer.MACHINES && c.machines() >= 0) b.append('\n').append(t("map.layer.MACHINES")).append(": ").append(num.whole(c.machines()));
                if (layer != MapLayer.ENTITIES && c.entities() >= 0) b.append('\n').append(t("map.layer.ENTITIES")).append(": ").append(num.whole(c.entities()));
                if (c.chunks() > 1) b.append('\n').append(t("map.loaded")).append(": ").append(t("num.of", num.whole(c.loadedChunks()), num.whole(c.chunks())));
                if (c.regionId() >= 0) b.append('\n').append(Names.region(ui.say, c.regionId()));
            }
        }
        ui.tip(m, b.toString());
    }

    /** What the colours mean; one scale for all cells in sight. */
    /** @param heat null when there is nothing to explain but the distances */
    private void legend(Rect r, Heat heat, boolean over) {
        int x = r.x(), y = r.y() + 3;
        if (heat == null) x -= 10;
        else if (layer == MapLayer.LOAD_STATUS || layer == MapLayer.FORCED) {
            String[] names = layer == MapLayer.FORCED ? new String[] {"map.forced.yes", "map.forced.no"} : new String[] {"map.status.all", "map.status.part"};
            int[] cols = layer == MapLayer.FORCED ? new int[] {Theme.heat(1), Theme.heat(0)} : new int[] {Theme.alpha(Theme.DATA, 136), Theme.alpha(Theme.DATA, 80)};
            for (int i = 0; i < names.length; i++) {
                ui.fill(x, y, 8, 8, cols[i]);
                x += 12 + ui.text(t(names[i]), x + 12, y, Theme.MUTED) + 12;
            }
        } else {
            String unit = sheet.unit.isEmpty() ? layer.unit : sheet.unit, a = "0", b = num.mark(heat.max() / 4, unit, false), c = num.mark(heat.max(), unit, true);
            x += ui.text(a, x, y, Theme.MUTED) + 5;
            int w = Math.min(120, Math.max(40, r.w() / 5));
            for (int i = 0; i < w; i += 2) ui.fill(x + i, y, 2, 8, over ? Theme.heatOver((i + 1.) / w) : Theme.heat((i + 1.) / w));
            ui.fill(x + w / 2, y - 2, 1, 2, Theme.MUTED);                                  // a quarter of the maximum sits in the middle
            Rect k = new Rect(x, y - 2, w, 12);
            ui.tip(k, t("map.scale", b + ("count".equals(unit) ? "" : " " + num.unit(unit))) + (sheet.precision.isEmpty() ? "" : "\n" + said(sheet.precision)));
            x += w + 5;
            x += ui.text(c, x, y, Theme.MUTED) + 10;
        }
        String s = scale();
        int sw = ui.width(s), len = (int) Math.round(blocks() * view.perBlock());
        int right = r.right() - sw;
        if (right - len - 6 < x) return;
        ui.text(s, right, y, Theme.FAINT);
        ui.fill(right - len - 5, y + 6, len, 1, Theme.FAINT);
        ui.fill(right - len - 5, y + 3, 1, 4, Theme.FAINT);
        ui.fill(right - 6, y + 3, 1, 4, Theme.FAINT);
    }

    /** A round length of about 60 pixels, as on a paper map. */
    private int blocks() {
        double want = 60 / view.perBlock();
        int b = 16;
        while (b * 2 <= want) b *= 2;
        return b;
    }

    private String scale() { return n("map.blocks", blocks()); }

    // ------------------------------------------------------------------ beside the map

    private void busiest(Rect r) {
        Rect k = ui.beginScroll(r, side);
        int x = k.x(), y = k.y(), w = k.w();
        ui.line(name(layer), new Rect(x, y, w, 10), Theme.INK, 0, true);
        y += 14;
        y += ui.para(t("map.layer." + layer.name() + ".more"), x, y, w, Theme.MUTED) + 4;
        if (!top.isEmpty() && layer != MapLayer.LOAD_STATUS) {
            y = heading(t("map.top"), x, y + 6, w);
            for (MapCell c : top) {
                Rect line = new Rect(x, y, w, 14);
                if (ui.hot(line)) ui.fill(line, Theme.RAISED);
                String v = value(c);
                int vw = ui.width(v);
                ui.line(title(c), new Rect(x + 2, y, w - vw - 10, 13), Theme.INK);
                ui.line(v, new Rect(x + w - vw - 2, y, vw, 13), Theme.MUTED);
                ui.bar(new Rect(x + 2, y + 12, w - 4, 1), c.value().value() / Math.max(1e-9, largest), Theme.MUTED);
                if (ui.pressed(line)) {
                    int side = 16 << c.zoom();
                    view.to(c.cellX() * side + side / 2., c.cellZ() * side + side / 2.);
                    pick(c.cellX() * side + side / 2, c.cellZ() * side + side / 2);
                    movedAt = ui.now();
                    hub.host.click();
                }
                y += 15;
            }
        } else if (!sheet.empty()) y += ui.para(t("map.top.none"), x, y + 4, w, Theme.FAINT) + 4;
        y += ui.para(t("map.how"), x, y + 8, w, Theme.FAINT) + 8;
        if (sheet.interval > 0) y += ui.para(t("map.interval", num.span(sheet.interval)), x, y + 2, w, Theme.FAINT) + 2;
        ui.endScroll(y + 4);
    }

    private void place(Rect r) {
        MapCell c = sheet == null ? null : sheet.atBlock(pickX, pickZ);
        Rect k = ui.beginScroll(r, side);
        int x = k.x(), y = k.y(), w = k.w();
        if (c == null) {
            ui.line(t("map.at", num.whole(pickX), num.whole(pickZ)), new Rect(x, y, w, 10), Theme.INK, 0, true);
            y += 14 + ui.para(t("why.loading"), x, y + 14, w, Theme.FAINT);
        } else y = cell(c, x, y, w);
        if (spot != null) {
            Live<List<WorldObject>> l = data().once(new Request.ObjectsAt(spot.dimension(), spot.x(), spot.y(), spot.z()));
            if (l.has()) for (WorldObject o : l.value()) {
                ui.fill(x, y + 4, w, 1, Theme.EDGE);
                y = object(o, null, false, x, y + 12, w);
            }
            else if (l.failed()) y += ui.para(net.nestworld.inspector.gui.Why.of(ui.say, l.state(), l.error()).title(), x, y + 8, w, Theme.FAINT) + 8;
        }
        ui.endScroll(y + 4);
    }

    private int cell(MapCell c, int x, int y, int w) {
        ui.line(title(c), new Rect(x, y, w - 14, 10), Theme.INK, 0, true);
        if (ui.iconButton(new Rect(x + w - 12, y - 1, 12, 12), Icon.CLOSE, t("map.unpick"), true)) unpick();
        y += 14;
        int wide = 16 << c.zoom();
        long bx = (long) c.cellX() * wide, bz = (long) c.cellZ() * wide;
        y = pair("X", t("map.range", num.whole(bx), num.whole(bx + wide - 1)), x, y, w);
        y = pair("Z", t("map.range", num.whole(bz), num.whole(bz + wide - 1)), x, y, w);
        switch (c.status()) {
            case HIDDEN -> { return y + ui.para(t("map.hidden.more"), x, y + 4, w, Theme.MUTED) + 6; }
            case NOT_LOADED -> { return y + ui.para(t("map.unloaded.more"), x, y + 4, w, Theme.MUTED) + 6; }
            case UNKNOWN -> { return y + ui.para(t("map.unmeasured"), x, y + 4, w, Theme.MUTED) + 6; }
            default -> { }
        }
        if (layer != MapLayer.LOAD_STATUS) y = pair(name(layer), value(c), x, y, w);
        if (layer != MapLayer.MACHINES) y = pair(t("map.layer.MACHINES"), num.count(c.machines()), x, y, w);
        if (layer != MapLayer.ENTITIES) y = pair(t("map.layer.ENTITIES"), num.count(c.entities()), x, y, w);
        if (c.chunks() > 1) y = pair(t("map.loaded"), t("num.of", num.whole(c.loadedChunks()), num.whole(c.chunks())), x, y, w);
        if (!c.objects().isEmpty()) {
            y = heading(t("map.objects"), x, y + 8, w);
            for (WorldObjectRef o : c.objects()) {
                if (ui.link(x, y, objectName(o), w)) { open = o; side.to(0); }
                y += 14;
            }
            if (c.machines() > c.objects().size()) y += ui.para(t("map.objects.some", num.whole(c.objects().size()), num.whole(c.machines())), x, y, w, Theme.FAINT) + 2;
        }
        if (c.regionId() == MapCell.MIXED) return y + ui.para(t("map.mixed"), x, y + 8, w, Theme.MUTED) + 8;
        RegionOutline o = sheet.regions.get(c.regionId());
        if (o == null) return c.regionId() < 0 ? y : pair(t("object.region"), "#" + c.regionId(), x, y, w);
        y = heading(Names.region(ui.say, o.regionId()), x, y + 8, w);
        y = pair(t("counter.tps"), num.tps(o.tps()), o.tps().isKnown() && o.tps().value() < 19 ? Theme.AMBER : Theme.INK, x, y, w);
        y = pair(t("counter.msptAvg"), num.ms(o.mspt()), x, y, w);
        y = pair(t("counter.msptP95"), num.ms(o.msptP95()), o.msptP95().isKnown() && o.msptP95().value() > Hub.BUDGET ? Theme.AMBER : Theme.INK, x, y, w);
        if (o.lagTicks().isKnown() && o.lagTicks().value() > 0) y = pair(t("counter.tickDebt"), num.measure(o.lagTicks()), Theme.AMBER, x, y, w);
        if (o.unattributedMs().isKnown()) {
            Rect line = new Rect(x, y - 1, w, 12);
            y = pair(t("map.rest"), num.ms(o.unattributedMs()), x, y, w);
            ui.tip(line, t("map.rest.tip"));
        }
        Flow f = new Flow(x, y + 4, x + w, Ui.BUTTON);
        if (hub.allowed(Tab.REGIONS)) {
            String s = t("mach.region");
            if (ui.button(f.take(ui.buttonWidth(s)), s)) hub.open(Tab.REGIONS, new RegionId(o.dimension(), o.regionId()));
        }
        return f.bottom() + 4;
    }

    private void thing(Rect r) {
        Live<WorldObject> l = data().poll(new Request.ObjectOf(open, 256), 2000);
        Rect in = r;
        if (picked) {
            String s = t("map.back");
            if (ui.button(new Rect(r.x(), r.y(), Math.min(r.w(), ui.buttonWidth(Icon.BACK, s)), Ui.BUTTON), Icon.BACK, s, Ui.Look.QUIET, true, false)) { open = null; return; }
            in = r.dropTop(22);
        }
        if (empty(in, l)) return;
        WorldObject o = l.value();
        if (follow) {
            follow = false;
            int[] b = !o.boxes().isEmpty() ? o.boxes().get(0) : !o.blocks().isEmpty() ? o.blocks().get(0) : null;
            if (b != null) {
                dimension = o.dimension();
                if (b.length >= 6) view.to((b[0] + b[3] + 1) / 2., (b[2] + b[5] + 1) / 2.); else view.to(b[0], b[2]);
                view.near();
                movedAt = 0;
            }
        }
        Rect k = ui.beginScroll(in, side);
        int y = object(o, null, false, k.x(), k.y(), k.w());
        ui.endScroll(y + 4);
    }
}
