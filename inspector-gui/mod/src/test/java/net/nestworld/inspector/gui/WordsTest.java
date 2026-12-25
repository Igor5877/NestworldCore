package net.nestworld.inspector.gui;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import net.nestworld.inspector.gui.ui.Say;
import net.nestworld.inspector.sdk.demo.DemoScenario;
import net.nestworld.inspector.sdk.model.Profile;
import org.junit.jupiter.api.Test;

/** The panel's words: every one it asks for exists, in both languages, with the same holes for values. */
class WordsTest {
    private static final Pattern PLAIN = Pattern.compile("(?:\\bt|say\\.t|\\bdrawn|\\.text|\\.number|\\.textFrom|\\.drawn)\\((?:-?\\d+, *)?\"([a-zA-Z0-9_.]+[a-zA-Z0-9_])\"(?!\\.equals)"),
            COUNTED = Pattern.compile("(?:\\bn|say\\.n)\\(\"([a-zA-Z0-9_.]+[a-zA-Z0-9_])\""), HOLE = Pattern.compile("%(\\d+\\$)?[sd]");

    @Test
    void everyWordOfTheSourcesExists() throws IOException {
        Map<String, String> uk = TestHost.lang("uk_ua"), en = TestHost.lang("en_us");
        Set<String> missing = new TreeSet<>();
        int found = 0;
        try (Stream<Path> files = Files.walk(Path.of("src/main/java/net/nestworld/inspector/gui"))) {
            for (Path p : (Iterable<Path>) files.filter(f -> f.toString().endsWith(".java"))::iterator) {
                String s = Files.readString(p);
                for (Matcher m = PLAIN.matcher(s); m.find(); found++) if (!uk.containsKey(Say.ROOT + m.group(1)) || !en.containsKey(Say.ROOT + m.group(1))) missing.add(p.getFileName() + ": " + m.group(1));
                for (Matcher m = COUNTED.matcher(s); m.find(); found++) for (String form : new String[] {".one", ".few", ".many"})
                    if (!uk.containsKey(Say.ROOT + m.group(1) + form)) missing.add(p.getFileName() + ": " + m.group(1) + form);
            }
        }
        assertTrue(found > 500, "the pattern finds the words: " + found);
        assertTrue(missing.isEmpty(), "no text for " + missing);
    }

    @Test
    void namesOfListsExist() {
        TestHost h = new TestHost("uk_ua");
        Say say = new Say(h);
        List<String> l = new ArrayList<>();
        for (Tab t : Tab.values()) l.add(t.key());
        for (DemoScenario s : DemoScenario.values()) l.add("scenario." + s.name());
        for (Profile p : Profile.values()) l.add("profile." + p.name());
        l.addAll(ActionDialog.risks());
        for (String k : l) assertTrue(say.has(k), k);
    }

    @Test
    void bothLanguagesHaveTheSameHoles() {
        Map<String, String> uk = TestHost.lang("uk_ua"), en = TestHost.lang("en_us");
        List<String> bad = new ArrayList<>();
        for (Map.Entry<String, String> e : uk.entrySet()) {
            if (!e.getKey().startsWith(Say.ROOT)) continue;
            if (!holes(e.getValue()).equals(holes(en.get(e.getKey())))) bad.add(e.getKey());
            String rest = HOLE.matcher(e.getValue().replace("%%", "")).replaceAll("");
            if (rest.indexOf('%') >= 0) bad.add(e.getKey() + " has a lone %");
        }
        assertTrue(bad.isEmpty(), bad.toString());
    }

    /** "%s" and "%1$s" may stand for the same thing, so the numbers are compared. */
    private static Set<String> holes(String s) {
        Set<String> out = new TreeSet<>();
        int i = 0;
        for (Matcher m = HOLE.matcher(s.replace("%%", "")); m.find(); ) out.add(m.group(1) == null ? String.valueOf(++i) : m.group(1).replace("$", ""));
        return out;
    }

    @Test
    void everyLetterIsInTheGamesFont() {
        GameFont f = GameFont.get();
        for (String locale : new String[] {"uk_ua", "en_us"}) {
            for (Map.Entry<String, String> e : TestHost.lang(locale).entrySet()) {
                if (!e.getKey().startsWith(Say.ROOT)) continue;
                e.getValue().codePoints().filter(c -> c != ' ' && c != '\n').forEach(c -> assertNotNull(f.glyph(c), () -> e.getKey() + " needs U+" + Integer.toHexString(c)));
            }
        }
    }
}
