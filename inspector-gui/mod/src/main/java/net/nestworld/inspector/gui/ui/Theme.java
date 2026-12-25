package net.nestworld.inspector.gui.ui;

import net.nestworld.inspector.sdk.model.Health;
import net.nestworld.inspector.sdk.model.RiskClass;

/**
 * Colours. The panel stays grey while the server is fine: a saturated colour in the content means "look here".
 * NestWorld red is the brand mark, the selected place and "critical"; blue and orange exist only to tell two
 * compared things apart (checked for colour-blind readers on this surface).
 */
public final class Theme {
    private Theme() {}

    public static final int BACKDROP = 0xB4060609, SHADOW = 0xFF070709, GROUND = 0xFF121216, PANEL = 0xFF19191E, WELL = 0xFF101014,
            RAISED = 0xFF222228, HOVER = 0xFF2C2C33, EDGE = 0xFF35353C, GRID = 0xFF26262C;
    public static final int INK = 0xFFF4F3F6, MUTED = 0xFFB5B5C0, FAINT = 0xFF8C8C97, OFF = 0xFF5C5C66;
    public static final int RED = 0xFFEC383D, RED_TEXT = 0xFFFF7A7D, RED_DEEP = 0xFF3A1A20, RED_HOVER = 0xFFFF5558;
    public static final int AMBER = 0xFFFFBB68, MINT = 0xFF60E3B0;
    /** The one data line of a chart, and the two sides of a comparison. */
    public static final int DATA = 0xFFCFCAD9, SIDE_A = 0xFF338CED, SIDE_B = 0xFFE76624;

    /** Load on the map: one hue, brighter where there is more. */
    private static final int[] HEAT = {0xFF2A1C17, 0xFF5A2D17, 0xFFA1481B, 0xFFEC7632, 0xFFFFD3AC};

    public static int heat(double t) {
        double k = Math.max(0, Math.min(1, t)) * (HEAT.length - 1);
        int i = Math.min(HEAT.length - 2, (int) k);
        return mix(HEAT[i], HEAT[i + 1], k - i);
    }

    /** The same scale for a picture of the ground below: nearly clear where little happens, solid where much does. */
    public static int heatOver(double t) {
        double k = Math.max(0, Math.min(1, t));
        return alpha(heat(.5 + k / 2), (int) (24 + 206 * k));
    }

    /** For text and small marks; always drawn next to a shape or a word. */
    public static int of(Health h) {
        return switch (h) {
            case NORMAL -> MINT;
            case WARNING -> AMBER;
            case CRITICAL -> RED_TEXT;
            case UNKNOWN -> FAINT;
        };
    }

    public static int of(RiskClass k) {
        return switch (k) {
            case READ, DIAGNOSTIC -> MINT;
            case MODIFY, DEVELOPER, UNKNOWN -> AMBER;
            case DISRUPTIVE, DESTRUCTIVE -> RED_TEXT;
        };
    }

    public static int alpha(int argb, int a) { return (argb & 0xFFFFFF) | (a & 255) << 24; }

    public static int mix(int a, int b, double t) {
        double k = Math.max(0, Math.min(1, t));
        int r = 0;
        for (int s = 0; s <= 24; s += 8) {
            int x = a >>> s & 255, y = b >>> s & 255;
            r |= (int) Math.round(x + (y - x) * k) << s;
        }
        return r;
    }
}
