package net.nestworld.inspector.gui.pages;

import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.TreeMap;
import net.nestworld.inspector.gui.data.Live;
import net.nestworld.inspector.sdk.world.MapCell;
import net.nestworld.inspector.sdk.world.MapLayer;
import net.nestworld.inspector.sdk.world.MapPage;
import net.nestworld.inspector.sdk.world.RegionOutline;

/**
 * The cells of one dimension, layer and zoom that have arrived so far. The server may send a shorter page than before
 * when a tick is busy, so what a page does not mention stays.
 */
final class Sheet {
    private static final int MOST = 60_000;
    final String dimension;
    final MapLayer layer;
    final int zoom;
    final Map<Integer, RegionOutline> regions = new TreeMap<>();
    private final Map<Long, MapCell> cells = new HashMap<>();
    private final Map<Live<?>, Integer> taken = new IdentityHashMap<>();
    int interval, version;
    String unit = "", attribution = "", precision = "";

    Sheet(String dimension, MapLayer layer, int zoom) {
        this.dimension = dimension;
        this.layer = layer;
        this.zoom = zoom;
    }

    boolean is(String d, MapLayer l, int z) { return dimension.equals(d) && layer == l && zoom == z; }

    private static long key(int x, int z) { return (long) x << 32 | z & 0xffffffffL; }

    MapCell at(int cellX, int cellZ) { return cells.get(key(cellX, cellZ)); }

    MapCell atBlock(int x, int z) { return at(Math.floorDiv(x, 16 << zoom), Math.floorDiv(z, 16 << zoom)); }

    boolean empty() { return cells.isEmpty(); }

    /** @param first the first page of an answer: it carries the outlines of the regions */
    void take(Live<MapPage> l, boolean first) {
        if (!l.has() || l.value().zoom() != zoom || Integer.valueOf(l.changes()).equals(taken.get(l))) return;
        if (taken.size() > 200) taken.clear();
        taken.put(l, l.changes());
        MapPage p = l.value();
        if (cells.size() > MOST) cells.clear();
        for (MapCell c : p.cells()) cells.put(key(c.cellX(), c.cellZ()), c);
        for (int id : p.removedRegions()) regions.remove(id);
        if (first) {
            if (!p.delta()) regions.clear();
            for (RegionOutline o : p.regions()) regions.put(o.regionId(), o);
        }
        interval = p.intervalSeconds();
        if (p.unit() != null) unit = p.unit();
        if (p.attribution() != null) attribution = p.attribution();
        if (p.precision() != null) precision = p.precision();
        version++;
    }
}
