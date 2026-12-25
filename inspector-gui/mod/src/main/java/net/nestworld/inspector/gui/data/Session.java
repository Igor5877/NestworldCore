package net.nestworld.inspector.gui.data;

import java.util.List;
import java.util.function.LongSupplier;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.demo.DemoProvider;
import net.nestworld.inspector.sdk.model.AccessProfile;
import net.nestworld.inspector.sdk.model.ConnectionState;
import net.nestworld.inspector.sdk.model.MetricHistory;
import net.nestworld.inspector.sdk.model.Permission;
import net.nestworld.inspector.sdk.model.PublicStatus;
import net.nestworld.inspector.sdk.model.Result;
import net.nestworld.inspector.sdk.model.ServerOverview;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/**
 * One source of data: the server the player is on, or the demo. Knows who the user is (as the server says) and keeps
 * the tick pulse, which every page shows.
 */
public final class Session implements AutoCloseable {
    public final Inspector in;
    public final Data data;
    /** Null for a real server. */
    public final DemoProvider demo;
    public final Pulse pulse = new Pulse();
    private final LongSupplier clock;
    private final Subscription change;
    private Subscription access;
    private ConnectionState connection;
    private AccessProfile who;
    private int epoch, seen = -1;
    private boolean filled, closed;

    public Session(Inspector in, DemoProvider demo, LongSupplier clock) {
        this.in = in;
        this.demo = demo;
        this.clock = clock;
        data = new Data(in, clock.getAsLong());
        connection = in.connection();
        change = in.onSessionChange(this::changed);
        listen();
    }

    private void listen() { if (access == null) access = in.access().subscribeProfile(this::who); }

    /** The panel is closed for now: all streams end. The next frame starts them again. */
    public void rest() {
        if (closed || access == null) return;
        access.close();
        access = null;
        data.rest();
        filled = false;
        seen = -1;
    }

    private void changed(ConnectionState s) {
        if (closed) return;
        connection = s;
        epoch++;
        filled = false;
        seen = -1;
        who = null;
        pulse.clear();
        data.reset();
        data.send(new Request.Access(), this::who);                // in case the stream does not repeat itself
    }

    private void who(Result<AccessProfile> r) {
        if (!closed && r != null && r.availability().hasValue()) who = r.value();
    }

    public void tick() {
        listen();
        long now = clock.getAsLong();
        data.tick(now);
        connection = in.connection();
        if (!ready() || who == null) return;
        if (can(Permission.VIEW_SERVER)) {
            Live<ServerOverview> o = overview();
            if (o.has() && o.changes() != seen) {
                seen = o.changes();
                pulse.put(o.asOf() / 1000, o.value().msptMean().orElse(Double.NaN), o.value().msptMax().orElse(Double.NaN));
            }
            if (!filled) {
                Live<MetricHistory> h = data.once(new Request.TelemetryHistory(1, List.of("mspt", "msptMax"), Pulse.SECONDS));
                if (h.has()) {
                    filled = true;
                    double[] mean = h.value().get("mspt"), max = h.value().get("msptMax");
                    long end = h.value().endEpochSecond();
                    for (int i = 0; i < mean.length; i++) {
                        if (!Double.isNaN(mean[i])) pulse.fill(end - (mean.length - 1 - i), mean[i], i < max.length ? max[i] : Double.NaN);
                    }
                } else if (h.failed()) {
                    filled = true;                                  // older server: the pulse starts empty
                }
            }
        } else if (can(Permission.VIEW_PUBLIC_METRICS)) {
            Live<PublicStatus> p = publicStatus();
            if (p.has() && p.changes() != seen) {
                seen = p.changes();
                if (p.value().mspt().isKnown()) pulse.put(p.asOf() / 1000, p.value().mspt().value(), Double.NaN);
            }
        }
    }

    public Live<ServerOverview> overview() { return data.stream(new Request.Overview()); }
    public Live<PublicStatus> publicStatus() { return data.stream(new Request.PublicStatusOf()); }

    /** The source's clock (the demo's own), for tokens and times that it sent. */
    public long sourceNow() { return demo != null ? demo.controls().now() : clock.getAsLong(); }

    public ConnectionState connection() { return connection; }
    public boolean ready() { return connection.status() == ConnectionState.Status.READY; }

    /** Grows with every new session, so that pages can forget what they had chosen. */
    public int epoch() { return epoch; }

    /** Null until the server has said it. */
    public AccessProfile who() { return who; }
    public boolean can(Permission p) { return who != null && who.has(p); }
    public boolean staff() { return can(Permission.VIEW_SERVER); }
    public boolean isDemo() { return in.isDemo(); }

    /** Ends the streams; a demo is closed with it, the game's own Inspector stays. */
    @Override
    public void close() {
        if (closed) return;
        closed = true;
        change.close();
        if (access != null) access.close();
        data.reset();
        if (demo != null) in.close();
    }
}
