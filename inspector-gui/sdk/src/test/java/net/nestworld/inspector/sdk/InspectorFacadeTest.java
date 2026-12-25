package net.nestworld.inspector.sdk;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicLong;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.model.*;
import net.nestworld.inspector.sdk.spi.Request;
import org.junit.jupiter.api.Test;

class InspectorFacadeTest {
    /** A fake "client thread": runs tasks only when drained. */
    static final class Queue implements Executor {
        final ArrayDeque<Runnable> q = new ArrayDeque<>();

        @Override
        public synchronized void execute(Runnable r) { q.add(r); }

        synchronized int drain() {
            int n = 0;
            while (!q.isEmpty()) { q.poll().run(); n++; }
            return n;
        }
    }

    @Test
    void resultsAreDeliveredOnlyOnTheClientThread() {
        Queue gui = new Queue();
        Inspector in = Inspector.create(new DemoProvider(), gui);
        var f = in.server().getOverview();
        assertFalse(f.isDone(), "not completed on the provider thread");
        assertEquals(1, gui.drain());
        assertTrue(f.isDone());
        int[] calls = {0};
        var s = in.server().subscribeOverview(r -> calls[0]++);
        assertEquals(0, calls[0]);
        gui.drain();
        assertEquals(1, calls[0]);
        s.close();
        in.close();
    }

    @Test
    void cacheMarksStaleAndCancelDropsAnswer() {
        AtomicLong now = new AtomicLong(0);
        DemoProvider p = new DemoProvider();
        Inspector in = Inspector.create(p, Runnable::run, now::get, 5_000);
        T.get(in.server().getOverview());
        assertEquals(Availability.AVAILABLE, in.cached(new Request.Overview()).orElseThrow().availability());
        now.set(6_000);
        assertEquals(Availability.STALE, in.cached(new Request.Overview()).orElseThrow().availability());
        p.controls().latency(1000);
        var f = in.server().getOverview();
        f.cancel(false);
        p.controls().advance(2000);
        assertTrue(f.isCancelled());
        in.close();
        assertEquals(ErrorCode.DISCONNECTED, T.get(in.server().getOverview()).error().code());
        assertEquals(0, in.openSubscriptions());
    }
}
