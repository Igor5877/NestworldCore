package net.nestworld.inspector.gui.logic;

/**
 * A position the SDK writes into ids: "minecraft:overworld@100,64,-330" (a machine) or "minecraft:overworld@32,-16"
 * (a chunk). Null when the id has another shape.
 */
public record Place(String dimension, int x, int y, int z, boolean chunk) {
    public static Place of(String id) {
        if (id == null) return null;
        int at = id.lastIndexOf('@');
        if (at <= 0) return null;
        String[] p = id.substring(at + 1).split(",");
        try {
            if (p.length == 3) return new Place(id.substring(0, at), Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()), Integer.parseInt(p[2].trim()), false);
            if (p.length == 2) return new Place(id.substring(0, at), Integer.parseInt(p[0].trim()), 0, Integer.parseInt(p[1].trim()), true);
        } catch (NumberFormatException e) {
            return null;
        }
        return null;
    }

    /** Middle of the place in blocks. */
    public int blockX() { return chunk ? x * 16 + 8 : x; }
    public int blockZ() { return chunk ? z * 16 + 8 : z; }

    public String text() { return chunk ? x + ", " + z : x + " " + y + " " + z; }
}
