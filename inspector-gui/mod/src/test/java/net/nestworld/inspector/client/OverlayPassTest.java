package net.nestworld.inspector.client;

import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class OverlayPassTest {
    @Test void multiplePassesSubmitOnlyOnce() {
        var frame = new OverlayPass<String>();
        frame.capture("first");
        frame.capture("main");
        assertEquals("main", frame.take());
        assertNull(frame.take());
        frame.capture("repeat");
        assertNull(frame.take());
        frame.reset();
        frame.capture("next");
        assertEquals("next", frame.take());
    }

    @Test void abandonedFrameNeverLeaksItsPose() {
        var frame = new OverlayPass<String>();
        frame.capture("abandoned");
        frame.reset();
        assertNull(frame.take());
        frame.capture("fresh");
        assertEquals("fresh", frame.take());
    }
}
