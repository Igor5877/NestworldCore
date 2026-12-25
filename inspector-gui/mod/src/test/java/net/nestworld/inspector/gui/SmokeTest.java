package net.nestworld.inspector.gui;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.Stream;
import net.nestworld.inspector.gui.ui.Say;
import net.nestworld.inspector.sdk.demo.DemoScenario;
import net.nestworld.inspector.sdk.model.Profile;
import org.junit.jupiter.api.Test;

/** Every page in every invented situation, for every kind of player and in small and large windows: it draws, in words that exist. */
class SmokeTest {
    private static final int[][] SIZES = {{960, 540}, {480, 270}, {640, 360}, {1920, 1080}};

    private record Case(DemoScenario scenario, Profile profile, int size, String locale) {}

    @Test
    void everyPageDraws() {
        List<Case> all = new ArrayList<>();
        for (DemoScenario s : DemoScenario.values()) for (Profile p : Profile.values()) for (int i = 0; i < 2; i++)
            all.add(new Case(s, p, (all.size() + i) % SIZES.length, all.size() % 2 == 0 ? "uk_ua" : "en_us"));
        List<String> bad = java.util.Collections.synchronizedList(new ArrayList<>());
        all.parallelStream().forEach(c -> {
            int[] z = SIZES[c.size];
            Preview v = new Preview(c.locale, c.scenario, c.profile, z[0], z[1]);
            String mark = new Say(v.host).t("demo.mark");
            v.run(2, 0);
            for (Tab t : Tab.values()) {
                if (!v.hub.allowed(t)) continue;
                try {
                    v.hub.open(t);
                    v.run(2, 0);
                    ImageCanvas k = v.frame(z[0] / 2., z[1] / 2.);
                    if (k.texts.stream().noneMatch(x -> x.s().equals(mark))) bad.add(c + " " + t + ": no demo mark");
                    if (!v.host.missing.isEmpty()) { bad.add(c + " " + t + ": no text for " + v.host.missing); v.host.missing.clear(); }
                } catch (RuntimeException | AssertionError e) {
                    bad.add(c + " " + t + ": " + e + " at " + Stream.of(e.getStackTrace()).limit(3).toList());
                }
            }
        });
        assertTrue(bad.isEmpty(), bad.size() + " faults, the first: " + String.join("\n", bad.subList(0, Math.min(12, bad.size()))));
    }
}
