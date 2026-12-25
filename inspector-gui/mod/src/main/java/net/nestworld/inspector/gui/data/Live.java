package net.nestworld.inspector.gui.data;

import net.nestworld.inspector.sdk.model.Availability;
import net.nestworld.inspector.sdk.model.InspectorError;
import net.nestworld.inspector.sdk.model.Result;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/**
 * What is known about one request: the last good value stays while a newer answer fails, together with the reason of
 * the failure. Belongs to the client thread.
 */
public final class Live<T> {
    final Request<T> request;
    private T value;
    private long at, asOf;
    private Result<T> last;
    private int changes;

    // kept by Data
    long touched, due, every;
    int failures;
    boolean queued, flying, closed;
    Subscription stream;

    Live(Request<T> request) { this.request = request; }

    void take(Result<T> r, long now) {
        if (r.availability() == Availability.LOADING) return;      // still on its way: not an answer
        last = r;
        changes++;
        if (r.availability().hasValue()) {
            value = r.value();
            at = now;
            asOf = r.asOfMillis();
            failures = 0;
        } else {
            failures++;
        }
    }

    /** The newest usable value, or null when there never was one. */
    public T value() { return value; }
    public boolean has() { return value != null; }

    /** Asked, and not answered yet in any way. */
    public boolean waiting() { return last == null; }

    /** The newest answer failed: what is shown (if anything) is older. */
    public boolean failed() { return last != null && !last.availability().hasValue(); }

    public Availability state() { return last == null ? Availability.LOADING : last.availability(); }
    public InspectorError error() { return last == null ? null : last.error(); }

    /** When the value arrived, by the client's clock. */
    public long at() { return at; }

    /** When the source took the value, by its own clock. */
    public long asOf() { return asOf; }

    /** How old the value is: by the time it arrived, and by the source's clock when the source itself calls it stale. */
    public long age(long now, long source) { return Math.max(now - at, state() == Availability.STALE ? source - asOf : 0); }

    /** Counts answers, so that a page can notice a new one. */
    public int changes() { return changes; }

    /** Is a request on its way (for a quiet "updating" sign)? */
    public boolean busy() { return queued || flying; }
}
