package net.nestworld.inspector.gui.ui;

/** Text being edited: caret, selection and the usual editing keys. Drawing is done by {@link Ui#field}. */
public final class Field {
    private String text = "";
    private int caret, anchor;
    private final int max;
    /** First visible character. */
    int from;

    public Field(int maxLength) { max = maxLength; }

    public String text() { return text; }
    public boolean isEmpty() { return text.isEmpty(); }
    public int caret() { return caret; }
    public int selectionStart() { return Math.min(caret, anchor); }
    public int selectionEnd() { return Math.max(caret, anchor); }
    public String selected() { return text.substring(selectionStart(), selectionEnd()); }

    public void set(String s) {
        text = clean(s);
        if (text.length() > max) text = text.substring(0, max);
        caret = anchor = text.length();
        from = 0;
    }

    public void caret(int at, boolean extend) {
        caret = Math.max(0, Math.min(text.length(), at));
        if (!extend) anchor = caret;
    }

    public void selectAll() {
        anchor = 0;
        caret = text.length();
    }

    /** Replaces the selection. */
    public void insert(String s) {
        String in = clean(s);
        int a = selectionStart(), b = selectionEnd(), room = max - (text.length() - (b - a));
        if (in.length() > room) in = in.substring(0, Math.max(0, room));
        text = text.substring(0, a) + in + text.substring(b);
        caret = anchor = a + in.length();
    }

    /** Replaces {@code start..end} (a chosen suggestion). */
    public void replace(int start, int end, String s) {
        anchor = Math.max(0, Math.min(text.length(), start));
        caret = Math.max(anchor, Math.min(text.length(), end));
        insert(s);
    }

    /** @return true when the key belongs to text editing */
    public boolean key(int key, int mods, java.util.function.Supplier<String> paste, java.util.function.Consumer<String> copy) {
        boolean word = Keys.control(mods), shift = Keys.shift(mods);
        switch (key) {
            case Keys.LEFT -> caret(!shift && caret != anchor && !word ? selectionStart() : word ? wordLeft() : caret - 1, shift);
            case Keys.RIGHT -> caret(!shift && caret != anchor && !word ? selectionEnd() : word ? wordRight() : caret + 1, shift);
            case Keys.HOME -> caret(0, shift);
            case Keys.END -> caret(text.length(), shift);
            case Keys.BACKSPACE -> {
                if (caret == anchor) caret(word ? wordLeft() : caret - 1, true);
                insert("");
            }
            case Keys.DELETE -> {
                if (caret == anchor) caret(word ? wordRight() : caret + 1, true);
                insert("");
            }
            case Keys.A -> { if (!word) return false; selectAll(); }
            case Keys.C -> { if (!word) return false; if (caret != anchor) copy.accept(selected()); }
            case Keys.X -> { if (!word) return false; if (caret != anchor) { copy.accept(selected()); insert(""); } }
            case Keys.V -> { if (!word) return false; insert(paste.get()); }
            default -> { return false; }
        }
        return true;
    }

    private int wordLeft() {
        int i = caret;
        while (i > 0 && text.charAt(i - 1) == ' ') i--;
        while (i > 0 && text.charAt(i - 1) != ' ') i--;
        return i;
    }

    private int wordRight() {
        int i = caret, n = text.length();
        while (i < n && text.charAt(i) != ' ') i++;
        while (i < n && text.charAt(i) == ' ') i++;
        return i;
    }

    private static String clean(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder(s.length());
        for (int i = 0; i < s.length(); i++) {
            char ch = s.charAt(i);
            if (ch == '\n' || ch == '\t') b.append(' ');
            else if (ch >= ' ' && ch != 127 && ch != '\u00a7') b.append(ch);
        }
        return b.toString();
    }
}
