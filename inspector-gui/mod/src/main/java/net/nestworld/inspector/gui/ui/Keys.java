package net.nestworld.inspector.gui.ui;

/** GLFW key codes, repeated here so that the panel needs no window library. */
public final class Keys {
    private Keys() {}

    public static final int SPACE = 32, A = 65, C = 67, F = 70, V = 86, X = 88, ESCAPE = 256, ENTER = 257, TAB = 258, BACKSPACE = 259,
            DELETE = 261, RIGHT = 262, LEFT = 263, DOWN = 264, UP = 265, PAGE_UP = 266, PAGE_DOWN = 267, HOME = 268, END = 269, F5 = 294,
            KP_ENTER = 335,
            MINUS = 45, EQUAL = 61, KP_SUBTRACT = 333, KP_ADD = 334;
    public static final int SHIFT = 1, CONTROL = 2, ALT = 4, SUPER = 8;

    /** Control, or Command on a Mac. */
    public static boolean control(int mods) { return (mods & (CONTROL | SUPER)) != 0; }
    public static boolean shift(int mods) { return (mods & SHIFT) != 0; }
}
