package net.nestworld.inspector.gui;

import net.nestworld.inspector.gui.ui.Rect;

/** Something in front of the page that has to be answered or closed first. */
public interface Dialog {
    /** Draws itself somewhere inside {@code screen}; returns false when it is done. */
    boolean draw(Rect screen);

    /** Escape was pressed; false when it may not be closed now. */
    default boolean cancel() { return true; }
}
