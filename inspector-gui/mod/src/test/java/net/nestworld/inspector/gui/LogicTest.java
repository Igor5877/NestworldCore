package net.nestworld.inspector.gui;

import static org.junit.jupiter.api.Assertions.*;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import net.nestworld.inspector.gui.logic.Bounds;
import net.nestworld.inspector.gui.logic.Heat;
import net.nestworld.inspector.gui.logic.Names;
import net.nestworld.inspector.gui.logic.Place;
import net.nestworld.inspector.gui.logic.Plain;
import net.nestworld.inspector.gui.logic.Said;
import net.nestworld.inspector.gui.logic.Series;
import net.nestworld.inspector.gui.logic.Syntax;
import net.nestworld.inspector.gui.logic.Values;
import net.nestworld.inspector.gui.logic.Verdict;
import net.nestworld.inspector.gui.logic.View;
import net.nestworld.inspector.gui.ui.Chart;
import net.nestworld.inspector.gui.ui.Num;
import net.nestworld.inspector.gui.ui.Rect;
import net.nestworld.inspector.gui.ui.Say;
import net.nestworld.inspector.gui.ui.Ui;
import net.nestworld.inspector.sdk.model.ErrorCode;
import net.nestworld.inspector.sdk.model.Health;
import net.nestworld.inspector.sdk.model.InspectorError;
import net.nestworld.inspector.sdk.model.Measure;
import net.nestworld.inspector.sdk.model.Permission;
import net.nestworld.inspector.sdk.model.SettingInfo;
import net.nestworld.inspector.sdk.world.MapLayer;
import org.junit.jupiter.api.Test;

/** What the panel works out by itself, away from any screen. */
class LogicTest {
    private static final Say UK = new Say(new TestHost("uk_ua")), EN = new Say(new TestHost("en_us"));

    // ------------------------------------------------------------------ map

    @Test
    void theBlockUnderTheMouseStaysWhenZooming() {
        Random r = new Random(1);
        for (int i = 0; i < 2000; i++) {
            View v = new View();
            v.size(200 + r.nextInt(900), 100 + r.nextInt(600));
            v.to(r.nextInt(20000) - 10000, r.nextInt(20000) - 10000);
            double px = r.nextInt(200), pz = r.nextInt(100);
            int bx = v.blockX(px), bz = v.blockZ(pz), by = r.nextBoolean() ? 1 : -1;
            double per = Math.max(1 / v.perBlock(), 1);
            if (!v.zoom(by, px, pz)) continue;
            assertEquals(bx, v.blockX(px), per + 1);
            assertEquals(bz, v.blockZ(pz), per + 1);
        }
    }

    @Test
    void theServerIsNeverAskedForMoreThanItGives() {
        Random r = new Random(2);
        for (int i = 0; i < 3000; i++) {
            View v = new View();
            v.size(1 + r.nextInt(2500), 1 + r.nextInt(1400));
            v.to(r.nextInt(60_000_000) - 30_000_000, r.nextInt(60_000_000) - 30_000_000);
            for (int k = r.nextInt(8); k > 0; k--) v.zoom(r.nextBoolean() ? 1 : -1, 10, 10);
            View.Area a = v.area();
            long cx = (a.maxX() - a.minX() + 1L) / 16, cz = (a.maxZ() - a.minZ() + 1L) / 16;
            assertTrue(cx * cz <= 1_048_576, cx + "x" + cz);
            assertTrue(a.minX() <= v.blockX(0) && a.maxX() >= v.blockX(0), "the left side is covered");
            assertEquals(0, Math.floorMod(a.minX(), 16 << a.zoom()));
        }
    }

    @Test
    void heatIsSteadyAndNeverAboveOne() {
        Heat quiet = Heat.of(MapLayer.DURATION, .01), hot = Heat.of(MapLayer.DURATION, 9.3);
        assertTrue(quiet.at(.01) < .2, "a quiet world does not glow");
        assertEquals(1, hot.at(1000));
        assertEquals(0, hot.at(0));
        assertEquals(0, hot.at(Double.NaN));
        assertTrue(hot.max() >= 9.3);
        for (double v = 0; v < 9; v += .5) assertTrue(hot.at(v) <= hot.at(v + .5));
    }

    @Test
    void placesAreReadFromIds() {
        assertEquals(new Place("minecraft:overworld", 100, 64, -330, false), Place.of("minecraft:overworld@100,64,-330"));
        Place c = Place.of("mod:a@b@-3,7");
        assertEquals("mod:a@b", c.dimension());
        assertTrue(c.chunk());
        assertEquals(-40, c.blockX());
        for (String s : new String[] {null, "", "@1,2,3", "x@1", "x@a,b,c", "group:12", "x@1,2,3,4"}) assertNull(Place.of(s), s);
    }

    @Test
    void aRegionThatReachesTheBorderOfTheWorldHasNoMiddle() {
        int far = 1_875_000;
        Bounds.Digits d = Long::toString;
        Bounds west = new Bounds(-far, -far, -3, far - 1), all = new Bounds(-far, -far, far - 1, far - 1), small = new Bounds(0, 0, 3, 1);
        assertTrue(west.open() && !west.whole() && all.whole() && !small.open());
        assertEquals("< -32", west.x(d));
        assertEquals("∞", west.z(d));
        assertEquals("32", small.x(d));
        assertEquals("≥ 48", new Bounds(3, 0, far, 1).x(d));
        Bounds near = west.near();
        assertTrue(near.maxX() == -3 && near.minX() < near.maxX() && near.maxX() - near.minX() < 100, "what a map can show");
        assertEquals(small, small.near());
    }

    // ------------------------------------------------------------------ numbers and words

    @Test
    void theCostOnMainIsToldPerTick() {
        assertEquals(5, Num.perTick(Measure.of(100, "ms/s")), 1e-9);
        assertEquals(5, Num.perTick(Measure.of(5, "ms/tick")), 1e-9);
        assertTrue(Double.isNaN(Num.perTick(Measure.unknown("ms/s"))) && Double.isNaN(Num.perTick(null)));
    }

    @Test
    void aServerThatOnlyJustStartedCountingIsNotBroken() {
        assertTrue(Why.warming(InspectorError.of(ErrorCode.NOT_SUPPORTED, "warming: MAIN cost counting starts with the first request; ask again in 2 s")));
        assertFalse(Why.warming(InspectorError.of(ErrorCode.NOT_SUPPORTED, "not served")));
        assertFalse(Why.warming(null));
    }

    @Test
    void numbersReadAsPeopleWriteThem() {
        Num uk = new Num(UK), en = new Num(EN);
        assertEquals("—", uk.ms(Measure.unknown("ms")));
        assertEquals("—", uk.tps(null));
        assertEquals("0", uk.whole(0));
        assertTrue(uk.whole(1234567).replace(' ', ' ').replace(' ', ' ').equals("1 234 567"), uk.whole(1234567));
        assertTrue(uk.ms(12.34).contains(","), uk.ms(12.34));
        assertTrue(en.ms(12.34).contains("."), en.ms(12.34));
    }

    @Test
    void ukrainianCountsHaveThreeForms() {
        for (long n : new long[] {1, 21, 101, 1001}) assertEquals("one", Say.form(n, true), "" + n);
        for (long n : new long[] {2, 3, 4, 22, 104}) assertEquals("few", Say.form(n, true), "" + n);
        for (long n : new long[] {0, 5, 11, 12, 13, 14, 25, 111, 112}) assertEquals("many", Say.form(n, true), "" + n);
        assertEquals("one", Say.form(1, false));
        assertEquals("many", Say.form(21, false));
    }

    @Test
    void theServersSentencesAreToldWithItsOwnNumbers() {
        String s = Said.known(UK, "threw 20 times within 60 s (threshold 20)");
        assertTrue(s.contains("20") && s.contains("60") && !s.contains("threw"), s);
        assertEquals("", Said.known(UK, "restart-only (mixins at class load)"), "said in another place");
        assertEquals("", Said.known(UK, null));
        String odd = "a sentence of a newer server with 3 numbers";
        assertEquals(odd, Said.known(UK, odd));
        assertTrue(Said.of(UK, odd).contains(odd) && !Said.of(UK, odd).equals(odd), "marked as the server's words");
        assertEquals(Said.known(UK, "not measured yet"), Said.known(UK, "unavailable: not measured yet"));
        assertTrue(Said.known(UK, "±0.05 ms (demo)").contains("0,05"));
        assertTrue(Said.known(EN, "±0.05 ms (demo)").contains("0.05"));
    }

    @Test
    void findingsAreNamedByTheirRule() {
        assertEquals("alert.dimSlow", Names.rule("alert:dimSlow:minecraft:overworld"));
        assertEquals("minecraft:the_nether", Names.issueDimension("alert:dimSlow:minecraft:the_nether"));
        assertNull(Names.issueDimension("server:tps"));
        assertEquals("overworld", Names.dim("minecraft:overworld"));
        assertEquals("aether:sky", Names.dim("aether:sky"));
        assertEquals("", Names.dim(null));
    }

    @Test
    void theVerdictNeverInventsAnything() {
        Num n = new Num(UK);
        Verdict ok = Verdict.of(UK, n, Measure.of(20, "tps"), Measure.of(18, "ms"), 400, List.of());
        assertEquals(Health.NORMAL, ok.level());
        Verdict slow = Verdict.of(UK, n, Measure.of(12, "tps"), Measure.of(83, "ms"), 400, List.of());
        assertEquals(Health.CRITICAL, slow.level());
        Verdict silent = Verdict.of(UK, n, Measure.of(20, "tps"), Measure.of(18, "ms"), 90_000, List.of());
        assertNotEquals(Health.NORMAL, silent.level(), "old numbers are not good news");
        Verdict nothing = Verdict.of(UK, n, Measure.unknown("tps"), Measure.unknown("ms"), 400, List.of());
        assertNotEquals(Health.NORMAL, nothing.level());
        assertFalse(nothing.title().matches(".*\\d.*"), nothing.title());
    }

    // ------------------------------------------------------------------ series

    @Test
    void seriesKeepTheirOrderAndGapsStayGaps() {
        assertEquals(List.of("mspt", "tps", "players", "zeta"), Series.sorted(List.of("zeta", "players", "mspt.max", "tps", "mspt")));
        assertEquals("ms", Series.unit("mspt"));
        assertEquals("count", Series.unit("somethingNew"));
        double x = Double.NaN;
        Series.Stats s = Series.Stats.of(new double[] {x, 10, x, 20, x}, new double[] {x, 12, x, 90, x}, 0, 4);
        assertEquals(2, s.points());
        assertEquals(15, s.mean());
        assertEquals(90, s.max());
        assertTrue(Double.isNaN(Series.Stats.of(new double[] {x, x}, new double[0], 0, 1).mean()));
        assertTrue(Double.isNaN(Series.last(new double[] {5, x, x, x, x, x, x})), "an old point is not the present");
    }

    @Test
    void axisEndsAreRound() {
        for (double v : new double[] {.013, .9, 1, 3.2, 47, 50, 51, 99, 101, 2048, 31_000}) {
            double n = Chart.nice(v);
            assertTrue(n >= v && n <= v * 2.6, v + " -> " + n);
        }
    }

    private static String peak(double[] v) {
        TestHost h = new TestHost("en_us");
        Ui ui = new Ui(h);
        ImageCanvas c = new ImageCanvas(400, 120, 0);
        ui.begin(c, 400, 120, -1, -1, false);
        new Chart("ms", 1_766_400_000_000L, 1000).line("a", 0xFFFFFFFF, v).limit(50, "limit", true).draw(ui, new Rect(0, 0, 400, 120));
        ui.end();
        StringBuilder b = new StringBuilder();
        for (ImageCanvas.Text t : c.texts) b.append(t.s()).append('|');
        return b.toString();
    }

    @Test
    void oneSpikeDoesNotFlattenTheChartAndIsStillNamed() {
        double[] v = new double[300];
        java.util.Arrays.fill(v, 9);
        String calm = peak(v);
        v[120] = 1800;
        String spike = peak(v);
        assertTrue(calm.contains("100 ms"), calm);
        assertTrue(spike.contains("100 ms"), "the scale stays where the usual values are: " + spike);
        assertTrue(spike.replaceAll("[^0-9|]", "").contains("1800|"), "the highest value is written out: " + spike);
        java.util.Arrays.fill(v, 1800);
        assertFalse(peak(v).contains("|100 ms"), "a slow server gets its real scale");
    }

    // ------------------------------------------------------------------ commands

    @Test
    void aCommandIsTakenApartAndPutTogether() {
        Syntax s = Syntax.of("nestworld status <dimension name> full");
        assertEquals(List.of("nestworld", "status", "<dimension name>", "full"), s.tokens());
        assertTrue(s.argument(2));
        assertEquals("dimension name", s.name(2));
        Map<Integer, String> v = new HashMap<>();
        assertEquals(2, s.missing(i -> v.getOrDefault(i, "")));
        assertEquals("nestworld status", s.line(4, i -> v.getOrDefault(i, "")));
        v.put(2, " minecraft:the_end ");
        assertEquals(-1, s.missing(i -> v.getOrDefault(i, "")));
        assertEquals("nestworld status minecraft:the_end full", s.line(4, i -> v.getOrDefault(i, "")));
        assertTrue(s.continues("nestworld", "sta") && s.continues("nestworld status", "anything") && !s.continues("nestworld", "x"));
    }

    // ------------------------------------------------------------------ settings

    private static SettingInfo setting(String type, String min, String max, List<String> of) {
        return new SettingInfo("k", "core", "regions", "", "", "", type, min, max, of, "1", "1", null, "DEFAULT", List.of("session"), true, false, false, Map.of(), 1,
                List.of(), "", List.of(), "", Permission.CHANGE_SETTINGS, List.of());
    }

    @Test
    void wrongValuesAreNoticedBeforeTheServerIsAsked() {
        SettingInfo i = setting("int", "1", "100", List.of());
        assertNull(Values.problem(i, " 50 "));
        assertEquals("range", Values.problem(i, "101"));
        assertEquals("number", Values.problem(i, "5,5"));
        assertEquals("number", Values.problem(i, "abc"));
        assertEquals("empty", Values.problem(i, "  "));
        assertNull(Values.problem(setting("int", null, null, List.of()), "10 000"));
        SettingInfo d = setting("double", "0", "1", List.of());
        assertNull(Values.problem(d, "0,5"));
        assertEquals("number", Values.problem(d, "NaN"));
        assertEquals("number", Values.problem(d, "Infinity"));
        assertEquals("choice", Values.problem(setting("enum", null, null, List.of("fine", "off")), "loud"));
        assertEquals("choice", Values.problem(setting("bool", null, null, List.of()), "yes"));
        assertNull(Values.problem(setting("duration", null, null, List.of()), "30 s"));
        assertEquals("duration", Values.problem(setting("duration", null, null, List.of()), "soon"));
        assertNull(Values.problem(setting("memory", null, null, List.of()), "512 MiB"));
        assertNull(Values.problem(setting("a-type-of-tomorrow", null, null, List.of()), "?"), "only the server can tell");
        assertTrue(Values.same(d, "0.50", "0,5") && !Values.same(d, "0.5", "0.6"));
        assertEquals("—", Values.said(UK, new Num(UK), i, null));
    }

    // ------------------------------------------------------------------ unknown shapes

    @Test
    void recordsWithoutASchemaAreShownWhateverTheyAre() {
        Map<String, Object> m = new HashMap<>();
        m.put("a", 1);
        m.put("list", List.of(1, 2, 3));
        m.put("deep", Map.of("x", Map.of("y", Map.of("z", List.of(Map.of("k", "v"))))));
        m.put("nothing", null);
        List<Plain.Row> rows = Plain.rows(m, 100);
        assertFalse(rows.isEmpty());
        assertTrue(Plain.rows(m, 3).size() <= 4, "cut off where asked");
        assertNull(Plain.numbers(List.of(1, "a")));
        assertArrayEquals(new double[] {1, 2.5}, Plain.numbers(List.of(1, 2.5)));
    }
}
