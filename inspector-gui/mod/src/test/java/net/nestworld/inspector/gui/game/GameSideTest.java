package net.nestworld.inspector.gui.game;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** The parts of the game side that work without a running game. */
class GameSideTest {
    @Test
    void theGroundIsReadFromThePlayerOutwards() {
        Set<List<Integer>> seen = new HashSet<>();
        int last = 0;
        for (int i = 0; i < 81; i++) {
            int[] o = Ground.spiral(i);
            int ring = Math.max(Math.abs(o[0]), Math.abs(o[1]));
            assertTrue(ring >= last, "never back inwards");
            last = ring;
            assertTrue(seen.add(List.of(o[0], o[1])), "no chunk twice");
        }
        assertEquals(4, last, "81 steps fill 9 x 9 chunks");
    }

    private static int edges(int[]... blocks) { return WorldMark.outline(List.of(blocks)).size(); }

    @Test
    void theOutlineHasNoLinesBetweenTouchingBlocks() {
        assertEquals(12, edges(new int[] {-5, 64, 7}));
        assertEquals(16, edges(new int[] {0, 0, 0}, new int[] {1, 0, 0}), "a bar of two: 12 + 4 longer sides");
        assertEquals(24, edges(new int[] {0, 0, 0}, new int[] {5, 0, 0}));
        List<int[]> cube = new ArrayList<>();
        for (int i = 0; i < 8; i++) cube.add(new int[] {i & 1, i >> 1 & 1, i >> 2});
        assertEquals(24, WorldMark.outline(cube).size(), "only the twelve sides of the cube, two blocks long each");
    }

    @Test
    void theHintSaysWhereToTurn() {
        assertEquals("ahead", GameHost.side(0, 10, 0));
        assertEquals("left", GameHost.side(10, 0, 0));                    // looking south, east is on the left
        assertEquals("right", GameHost.side(-10, 0, 0));
        assertEquals("behind", GameHost.side(0, -10, 0));
        assertEquals("ahead", GameHost.side(-10, 0, 90));
        assertEquals("ahead", GameHost.side(-10, 0, 90 - 720));
        assertEquals("here", GameHost.side(.5, .5, 33));
    }

    @Test
    void theTextSizeLeavesRoomForAPage() {
        for (int[] z : new int[][] {{854, 480}, {1280, 720}, {1920, 1080}, {2560, 1440}, {3840, 2160}, {320, 240}}) {
            int s = GameHost.best(z[0], z[1], 9);
            assertTrue(s >= 1 && s <= GameHost.most(z[0], z[1]), z[0] + ": " + s);
        }
        assertEquals(1, GameHost.best(3840, 2160, 1), "a player with small text keeps it small");
    }
}
