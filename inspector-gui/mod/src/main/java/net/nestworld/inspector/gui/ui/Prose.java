package net.nestworld.inspector.gui.ui;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Text with the little markdown that help articles use: paragraphs, {@code **bold**}, {@code *stress*}, {@code `code`},
 * lists and headings. It is laid out once for a width and then only drawn.
 */
public final class Prose {
    private static final int PLAIN = 0, BOLD = 1, CODE = 2;

    /** @param joined no space before it */
    record Word(String s, int style, boolean joined) {}

    record Run(String s, int style, int x, int y) {}

    private record Laid(List<Run> runs, List<Integer> dots, int height) {}

    private final Map<String, Laid> laid = new HashMap<>();

    /** Draws the text and returns its height. */
    public int draw(Ui ui, String text, int x, int y, int w, int colour) {
        if (laid.size() > 400) laid.clear();
        Laid l = laid.computeIfAbsent(w + "|" + text, k -> lay(ui, text, w));
        for (int d : l.dots) ui.fill(x + 2, y + d + 3, 2, 2, Theme.FAINT);
        for (Run r : l.runs) {
            if (!ui.visible(y + r.y, Ui.LINE)) continue;
            if (r.style == CODE) ui.fill(x + r.x - 1, y + r.y - 1, ui.width(r.s) + 2, Ui.LINE, Theme.RAISED);
            if (r.style == BOLD) ui.bold(r.s, x + r.x, y + r.y, colour); else ui.text(r.s, x + r.x, y + r.y, colour);
        }
        return l.height;
    }

    private Laid lay(Ui ui, String text, int w) {
        List<Run> runs = new ArrayList<>();
        List<Integer> dots = new ArrayList<>();
        int y = 0;
        for (String block : blocks(text)) {
            boolean head = block.startsWith("#"), item = block.startsWith("- ");
            String body = head ? block.replaceFirst("^#+\\s*", "") : item ? block.substring(2) : block;
            int left = item ? 10 : 0, x = left;
            if (y > 0) y += item ? 1 : 5;
            if (item) dots.add(y);
            for (Word d : words(body)) {
                int style = head ? BOLD : d.style, gap = d.joined || x == left ? 0 : ui.width(" ");
                String s = d.s;
                int ww = ui.width(s, style == BOLD);
                if (x > left && x + gap + ww > w) { x = left; gap = 0; y += Ui.LINE; }
                while (left + ww > w && s.length() > 1) {                                  // an id longer than the line
                    int n = s.length();
                    while (n > 1 && left + ui.width(s.substring(0, n), style == BOLD) > w) n--;
                    runs.add(new Run(s.substring(0, n), style, left, y));
                    s = s.substring(n);
                    ww = ui.width(s, style == BOLD);
                    y += Ui.LINE;
                }
                if (s.isEmpty()) continue;
                runs.add(new Run(s, style, x + gap, y));
                x += gap + ww;
            }
            y += Ui.LINE;
        }
        return new Laid(runs, dots, y);
    }

    /** Paragraphs, "- items" and "# headings"; single line breaks inside a paragraph mean nothing. */
    static List<String> blocks(String text) {
        List<String> out = new ArrayList<>();
        StringBuilder at = new StringBuilder();
        for (String raw : text.split("\n", -1)) {
            String s = raw.strip();
            boolean item = s.startsWith("- ") || s.startsWith("* ") || s.matches("\\d+[.)] .*"), head = s.matches("#{1,6} .*");
            if ((s.isEmpty() || item || head) && at.length() > 0) { out.add(at.toString()); at.setLength(0); }
            if (s.isEmpty()) continue;
            if (head) { out.add(s); continue; }
            if (at.length() > 0) at.append(' ');
            at.append(s.startsWith("* ") ? "- " + s.substring(2) : s);
        }
        if (at.length() > 0) out.add(at.toString());
        return out;
    }

    static List<Word> words(String s) {
        List<Word> out = new ArrayList<>();
        StringBuilder w = new StringBuilder();
        int style = PLAIN;
        boolean joined = false;
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean code = style == CODE;
            if (c == '\\' && !code && i + 1 < s.length() && "*`_\\#-".indexOf(s.charAt(i + 1)) >= 0) { w.append(s.charAt(++i)); continue; }
            if (c == ' ') {
                if (w.length() > 0) { out.add(new Word(w.toString(), style, joined)); w.setLength(0); }
                joined = false;
                continue;
            }
            if (c == '`' || c == '*' && !code) {
                boolean two = c == '*' && i + 1 < s.length() && s.charAt(i + 1) == '*';
                if (c == '*' && !two && !stress(s, i)) { w.append(c); continue; }
                if (w.length() > 0) { out.add(new Word(w.toString(), style, joined)); w.setLength(0); joined = true; }
                if (c == '`') style = code ? PLAIN : CODE;
                else if (two) { style = style == BOLD ? PLAIN : BOLD; i++; }              // a single star only leans, which this font cannot
                continue;
            }
            w.append(c);
        }
        if (w.length() > 0) out.add(new Word(w.toString(), style, joined));
        return out;
    }

    /** A star that touches a word is a mark; one standing alone is a star. */
    private static boolean stress(String s, int i) {
        boolean before = i > 0 && s.charAt(i - 1) != ' ', after = i + 1 < s.length() && s.charAt(i + 1) != ' ';
        return before != after || before && !Character.isDigit(s.charAt(i - 1));
    }
}
