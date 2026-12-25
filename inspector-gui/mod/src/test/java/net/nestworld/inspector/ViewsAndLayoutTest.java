package net.nestworld.inspector;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.nestworld.inspector.model.GraphMath;
import net.nestworld.inspector.model.Layout;
import net.nestworld.inspector.model.NbtText;
import net.nestworld.inspector.model.Views;
import org.junit.jupiter.api.Test;

class ViewsAndLayoutTest {
    @Test
    void historyCentiAndNaN() {
        CompoundTag t = new CompoundTag();
        t.putInt("tier", 1);
        t.putInt("step", 10);
        CompoundTag s = new CompoundTag();
        s.putIntArray("tps", new int[] {2000, Integer.MIN_VALUE, 1850});
        t.put("s", s);
        Views.History h = Views.history(t);
        assertEquals(10, h.stepSeconds());
        float[] v = h.get("tps");
        assertEquals(20f, v[0]);
        assertTrue(Float.isNaN(v[1]));
        assertEquals(18.5f, v[2], 1e-4);
        assertEquals(0, h.get("missing").length);
    }

    @Test
    void regionsAndNearIndexing() {
        CompoundTag t = new CompoundTag();
        ListTag dims = new ListTag();
        CompoundTag d = new CompoundTag();
        d.putString("id", "minecraft:overworld");
        d.putInt("band", 2);
        ListTag rl = new ListTag();
        CompoundTag r = new CompoundTag();
        r.putInt("id", 7);
        r.putIntArray("b", new int[] {-10, -10, 9, 9});
        r.putFloat("ms", 3.5f);
        rl.add(r);
        CompoundTag bad = new CompoundTag();
        bad.putIntArray("b", new int[] {1});
        rl.add(bad);
        d.put("regions", rl);
        dims.add(d);
        t.put("dims", dims);
        List<Views.DimRegions> l = Views.regions(t);
        assertEquals(1, l.get(0).regions().size(), "a malformed region is skipped");
        assertEquals(7, l.get(0).at(0, 0).id());
        assertNull(l.get(0).at(10, 0));
        assertEquals(400, l.get(0).regions().get(0).chunks());
        Views.Region world = new Views.Region(0, -1875000, -1875000, 1875000, 1875000, 1f, false, 0);
        assertEquals(3750001L * 3750001L, world.chunks(), "a world-sized region must not overflow");

        CompoundTag n = new CompoundTag();
        n.putInt("cx", 5);
        n.putInt("cz", 5);
        n.putInt("r", 1);
        n.putIntArray("chunks", new int[] {1, 2, 3, 4, 5, 6, 7, 8, 9});
        n.putByteArray("flags", new byte[] {0, 0, 0, 0, 3, 0, 0, 0, 0});
        Views.Near near = Views.near(n);
        assertEquals(1, near.chunkRegion(4, 4));
        assertEquals(5, near.chunkRegion(5, 5));
        assertEquals(9, near.chunkRegion(6, 6));
        assertEquals(Views.NONE, near.chunkRegion(7, 5));
        assertEquals(3, near.chunkFlags(5, 5));
    }

    @Test
    void graphMath() {
        float[][] c = GraphMath.columns(new float[] {1, 3, Float.NaN, Float.NaN, 5, 7}, 3);
        assertEquals(2f, c[2][0]);
        assertTrue(Float.isNaN(c[2][1]));
        assertEquals(7f, c[1][2]);
        float[][] wide = GraphMath.columns(new float[] {4}, 5);
        for (int x = 0; x < 5; x++) assertEquals(4f, wide[2][x]);
        assertEquals(50f, GraphMath.niceMax(12f, 50f));
        assertEquals(100f, GraphMath.niceMax(73f, 50f));
        assertEquals(250f, GraphMath.niceMax(201f, 50f));
        assertEquals(0, GraphMath.y(100f, 100f, 50));
        assertEquals(49, GraphMath.y(0f, 100f, 50));
        assertEquals(0xFF55DD55, GraphMath.loadColor(10));
        assertEquals(0xFFFF5555, GraphMath.loadColor(60));
        for (int id = 0; id < 500; id++) {
            int col = GraphMath.regionColor(id);
            int r = (col >> 16) & 255, g = (col >> 8) & 255, b = col & 255;
            assertFalse(r > 200 && g < 80 && b < 80, "region colours are never MAIN red: id " + id);
        }
    }

    @Test
    void tabsFitAtGuiScale2to4() {
        List<String> labels = List.of("Overview", "Dimensions & regions", "Mods", "Memory", "Pins", "Addons", "Why it dropped");
        List<String> uk = List.of("Огляд", "Виміри й регіони", "Моди", "Пам'ять", "Піни", "Аддони", "Чому просіло");
        // 1920x1080 at GUI scale 2/3/4 and 1280x720 at scale 3 (= 427 x 240)
        int[][] screens = {{960, 540}, {640, 360}, {480, 270}, {427, 240}};
        for (List<String> ls : List.of(labels, uk)) {
            for (int[] sc : screens) {
                List<Layout.Rect> tabs = Layout.tabs(ls, sc[0], s -> s.length() * 6);   // vanilla font: ~6 px per char
                for (Layout.Rect r : tabs) {
                    assertTrue(r.x() >= Layout.MARGIN && r.right() <= sc[0] - Layout.MARGIN, "tab inside screen " + sc[0] + ": " + r);
                }
                for (int i = 0; i < tabs.size(); i++) for (int j = i + 1; j < tabs.size(); j++) {
                    Layout.Rect a = tabs.get(i), b = tabs.get(j);
                    boolean overlap = a.x() < b.right() && b.x() < a.right() && a.y() < b.bottom() && b.y() < a.bottom();
                    assertFalse(overlap, "tabs overlap at width " + sc[0]);
                }
                Layout.Rect c = Layout.content(tabs, sc[0], sc[1], 11);
                assertTrue(c.h() >= 120, "content keeps at least 120 px at " + sc[0] + "x" + sc[1] + ": " + c);
            }
        }
        assertEquals(0, Layout.clampScroll(-5, 10, 20));
        assertEquals(5, Layout.clampScroll(9, 15, 10));
    }

    @Test
    void nbtTextRendersNestedSections() {
        CompoundTag t = new CompoundTag();
        t.putInt("grids", 3);
        CompoundTag inner = new CompoundTag();
        inner.putString("thread", "MAIN");
        t.put("blocker", inner);
        ListTag l = new ListTag();
        CompoundTag e = new CompoundTag();
        e.putLong("size", 42);
        l.add(e);
        t.put("list", l);
        t.putIntArray("arr", new int[] {1, 2, 3});
        List<String> lines = NbtText.lines(t, 50);
        assertTrue(lines.contains("arr: [1, 2, 3]"), lines.toString());
        assertTrue(lines.contains("blocker:"));
        assertTrue(lines.contains("  thread: MAIN"));
        assertTrue(lines.contains("list: [1]"));
        assertTrue(lines.contains("    size: 42"));
        List<String> capped = NbtText.lines(t, 2);
        assertEquals("…", capped.get(capped.size() - 1));
        List<String> unused = new ArrayList<>();
        assertTrue(unused.isEmpty());
    }
}
