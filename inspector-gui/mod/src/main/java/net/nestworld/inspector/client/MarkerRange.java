package net.nestworld.inspector.client;

final class MarkerRange {
    static final int MAX_RAYS = 192;

    static int blocks(int chunks) { return chunks * 16; }

    // Rows arrive nearest first. Sample across the visible list so a dense foreground
    // cannot spend the entire ray budget before any distant machines are checked.
    static int sample(int i, int count) {
        return count <= MAX_RAYS ? i : (int)((long)i * (count-1) / (MAX_RAYS-1));
    }
}
