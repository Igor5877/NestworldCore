package net.nestworld.inspector;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.nestworld.inspector.client.InspectorScreen;
import net.nestworld.inspector.model.InspectorModel;
import org.junit.jupiter.api.Test;

/** Every translation key the code uses exists in English AND Ukrainian, and both files have the same keys. */
class LangTest {
    static Set<String> keys(String file) throws Exception {
        JsonObject o = JsonParser.parseString(Files.readString(Path.of("src/main/resources/assets/nestworld_inspector/lang", file))).getAsJsonObject();
        return new HashSet<>(o.keySet());
    }

    @Test
    void sameKeysAndAllUsedKeysPresent() throws Exception {
        Set<String> en = keys("en_us.json"), uk = keys("uk_ua.json");
        assertEquals(en, uk, "en_us and uk_ua must have the same keys");
        Set<String> used = new HashSet<>();
        Pattern lit = Pattern.compile("\"(nestworld_inspector\\.[a-z0-9_.]+[a-z0-9_])\"");
        Pattern tr = Pattern.compile("tr\\(\"([a-z0-9_.]+)\"\\)");
        try (Stream<Path> files = Files.walk(Path.of("src/main/java"))) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                String src = Files.readString(p);
                Matcher m = lit.matcher(src);
                while (m.find()) if (!m.group(1).endsWith(".")) used.add(m.group(1));
                m = tr.matcher(src);
                while (m.find()) used.add("nestworld_inspector." + m.group(1));
            }
        }
        for (String t : InspectorScreen.TABS) used.add("nestworld_inspector.tab." + t);
        for (InspectorModel.State s : InspectorModel.State.values()) {
            used.add("nestworld_inspector.state." + s.name().toLowerCase());
            used.add("nestworld_inspector.short." + s.name().toLowerCase());
        }
        for (String t : new String[] {"10m", "2h", "24h"}) used.add("nestworld_inspector.tier." + t);
        for (String o : new String[] {"off", "regions", "block_entities"}) {
            used.add("nestworld_inspector.overlay." + o);
            used.add("nestworld_inspector.hud.legend." + o);
        }
        for (String a : new String[] {"lowTps", "dimSlow", "heapGrowth", "heapTrend", "containerPressure", "fullGc", "autoPin", "counter", "event"}) {
            used.add("nestworld_inspector.alert." + a);   // keys the Core sends (InspectorAlerts)
        }
        for (byte r = 0; r <= 10; r++) used.add("nestworld_inspector.reason." + net.nestworld.inspector.model.Views.reasonKey(r));
        for (String k : new String[] {"mod", "be", "entity"}) used.add("nestworld_inspector.pins.kind." + k);
        used.add("key.nestworld_inspector.open");
        used.add("key.nestworld_inspector.overlay");
        used.add("key.categories.nestworld_inspector");
        Set<String> missing = new HashSet<>(used);
        missing.removeAll(en);
        assertTrue(missing.isEmpty(), "missing translation keys: " + missing);
    }
}
