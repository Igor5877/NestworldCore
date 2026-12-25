package net.nestworld.inspector.gui;

import java.util.List;
import java.util.concurrent.Executor;
import net.nestworld.inspector.gui.logic.Terrain;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.world.WorldObject;

/** What the panel asks of the game around it. Nothing here talks to a server: data comes only from the SDK. */
public interface Host {
    /** Where the player stands in the world the client shows. */
    record Here(String dimension, double x, double y, double z, float yaw) {}

    /** Text for a full translation key; the key itself when there is none. */
    String translate(String key, Object... args);

    boolean hasTranslation(String key);

    /** {@code uk_ua} or {@code en_us}: the two languages the SDK's texts exist in. */
    String locale();

    long now();

    /** The key the player gave to "open" or "overlay", as the game names it; "" when it has none. */
    String key(String what);

    /** The game's Inspector; it lives as long as the game. */
    Inspector network();

    /** Runs things on the client thread. */
    Executor client();

    /** Null outside a world. */
    Here here();

    void click();

    void copy(String text);

    String paste();

    /** What the game itself wrote into the chat since then, oldest first: that is how a server answers a command. */
    List<String> chat(long since);

    /** Uploads a validated PNG once; the key is what {@code Canvas.image} draws. Null when it cannot be shown. */
    String image(String id, byte[] png);

    /** Ground the client itself has seen, or null when there is none to show. */
    Terrain terrain();

    /**
     * What the client itself sees at that place of the world it shows.
     * @param name    the block's name in the player's language
     * @param machine the type id of its block entity, "" without one
     */
    record Seen(String name, String machine) {}

    /** Null when the place is not loaded here or lies in another dimension. Never asked for in the demo. */
    default Seen seen(String dimension, int x, int y, int z) { return null; }

    /** Outlines the object's blocks and returns to the world to look at them, or clears the outline when it is already shown. */
    void highlight(WorldObject o);

    boolean highlighted(WorldObject o);

    /** The older screen with machines around the player and the marks in the world; false when it is not available. */
    boolean openNearby();

    /** Small settings of this player, kept by the game's config (the panel itself touches no file). */
    String pref(String key, String fallback);

    void keep(String key, String value);

    /** Text one size larger (+1) or smaller (-1); false at the end of the range. */
    boolean zoom(int by);

    void close();
}
