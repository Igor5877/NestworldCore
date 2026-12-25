package net.nestworld.inspector.gui.data;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.Availability;
import net.nestworld.inspector.sdk.model.ErrorCode;
import net.nestworld.inspector.sdk.model.InspectorError;
import net.nestworld.inspector.sdk.model.Result;
import net.nestworld.inspector.sdk.spi.Request;

/**
 * The panel's one way to the SDK. A page says while drawing what it shows ({@link #stream}, {@link #poll},
 * {@link #once}); what no page asks for any more is closed by itself. Requests go out within the server's limits:
 * a few at a time, evenly spread, and later again after "busy".
 */
public final class Data {
    /** The server allows 8 streams; one is left for others who use the same Inspector. */
    static final int STREAMS = 7;
    static final int FLYING = 3;
    private static final double PER_SECOND = 8, BURST = 12;
    private static final long IDLE = 1500, FORGET = 120_000, SLOW = 20_000;

    private final Inspector in;
    private final Map<Request<?>, Live<?>> all = new LinkedHashMap<>();
    private final ArrayDeque<Live<?>> waiting = new ArrayDeque<>();
    private final ArrayDeque<Runnable> urgent = new ArrayDeque<>();
    private long now, filled;
    private double tokens = BURST;
    private int flying, generation;
    private boolean resting;

    public Data(Inspector in, long now) {
        this.in = in;
        this.now = filled = now;
    }

    @SuppressWarnings("unchecked")
    private <T> Live<T> live(Request<T> r) {
        Live<T> l = (Live<T>) all.get(r);
        if (l == null) all.put(r, l = new Live<>(r));
        l.touched = now;
        return l;
    }

    /** Values pushed by the server while the page is open. */
    public <T> Live<T> stream(Request<T> r) {
        Live<T> l = live(r);
        if (l.stream != null || now < l.due || resting) return l;
        if (streams() >= STREAMS) return poll(r, 2000);
        int g = generation;
        l.stream = in.subscribe(r, x -> {
            if (g != generation || l.closed) return;
            l.take(x, now);
            if (l.failed()) {
                // the server ended or refused the stream: close it and try again later
                if (l.stream != null) { l.stream.close(); l.stream = null; }
                l.due = now + pause(x, l.failures);
            }
        });
        if (l.failed() && l.stream != null) { l.stream.close(); l.stream = null; }     // refused at once
        return l;
    }

    /** Asked again and again while the page is open. */
    public <T> Live<T> poll(Request<T> r, long everyMillis) {
        Live<T> l = live(r);
        l.every = everyMillis;
        if (!l.busy() && l.stream == null && now >= l.due && !resting) ask(l);
        return l;
    }

    /** Asked once; {@link #refresh} asks again. */
    public <T> Live<T> once(Request<T> r) { return poll(r, Long.MAX_VALUE / 4); }

    /** What is known already, without asking. */
    @SuppressWarnings("unchecked")
    public <T> Live<T> peek(Request<T> r) { return (Live<T>) all.get(r); }

    public void refresh(Request<?> r) {
        Live<?> l = all.get(r);
        if (l == null) return;
        l.due = 0;
        l.failures = 0;
    }

    /** After a change on the server: everything on the screen is asked again. */
    public void refreshAll() { for (Live<?> l : all.values()) if (l.stream == null) { l.due = 0; l.failures = 0; } }

    /** One request made by the user (an action, a preview): goes before all others and is never repeated. */
    public <T> void send(Request<T> r, Consumer<Result<T>> done) {
        int g = generation;
        urgent.add(() -> {
            flying++;
            in.request(r).whenComplete((x, t) -> {
                if (g != generation) return;
                flying--;
                done.accept(x != null ? x : Result.error(InspectorError.of(ErrorCode.SERVER_ERROR, String.valueOf(t)),
                        net.nestworld.inspector.sdk.model.Source.CLIENT));
            });
        });
    }

    private void ask(Live<?> l) {
        l.queued = true;
        waiting.add(l);
    }

    private <T> void go(Live<T> l) {
        l.queued = false;
        l.flying = true;
        flying++;
        int g = generation;
        in.request(l.request).whenComplete((x, t) -> {
            if (g != generation) return;
            flying--;
            l.flying = false;
            Result<T> r = x != null ? x : Result.error(InspectorError.of(ErrorCode.SERVER_ERROR, String.valueOf(t)),
                    net.nestworld.inspector.sdk.model.Source.CLIENT);
            l.take(r, now);
            l.due = r.availability().hasValue() ? now + l.every : now + Math.min(pause(r, l.failures), Math.max(l.every, SLOW));
        });
    }

    /** How long to wait after a failure; a refusal is asked again only rarely. */
    private static long pause(Result<?> r, int failures) {
        InspectorError e = r.error();
        if (e != null && e.retryable()) return Math.min(16_000, 1000L << Math.min(4, Math.max(0, failures - 1)));
        if (net.nestworld.inspector.gui.Why.warming(e)) return 2500;
        return r.availability() == Availability.UNAVAILABLE ? SLOW : 60_000;
    }

    public void tick(long time) {
        now = time;
        resting = false;
        tokens = Math.min(BURST, tokens + Math.max(0, now - filled) / 1000.0 * PER_SECOND);
        filled = now;
        while (!urgent.isEmpty() && tokens >= 1) {
            tokens--;
            urgent.poll().run();
        }
        while (!waiting.isEmpty() && flying < FLYING && tokens >= 1) {
            Live<?> l = waiting.poll();
            if (now - l.touched > IDLE) { l.queued = false; continue; }       // the page has gone on
            tokens--;
            go(l);
        }
        for (Iterator<Live<?>> i = all.values().iterator(); i.hasNext(); ) {
            Live<?> l = i.next();
            long idle = now - l.touched;
            if (idle > IDLE && l.stream != null) {
                l.stream.close();
                l.stream = null;
                l.due = 0;
            }
            if (idle > FORGET && !l.busy()) {
                l.closed = true;
                i.remove();
            }
        }
    }

    public int streams() {
        int n = 0;
        for (Live<?> l : all.values()) if (l.stream != null) n++;
        return n;
    }

    public int flying() { return flying; }

    /** The panel was closed, perhaps in the middle of a frame: nothing is asked until the next one begins. */
    public void rest() {
        reset();
        resting = true;
    }

    /** A new session: nothing of the old one may stay on the screen. */
    public void reset() {
        generation++;
        List<Live<?>> old = new ArrayList<>(all.values());
        all.clear();
        waiting.clear();
        urgent.clear();
        flying = 0;
        for (Live<?> l : old) {
            l.closed = true;
            if (l.stream != null) l.stream.close();
        }
    }
}
