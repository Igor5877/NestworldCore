package net.nestworld.inspector.sdk.model;

import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * Every answer of the SDK: availability + value (when any) + error (when any) + provenance.
 *
 * @param availability see {@link Availability}
 * @param value        present when {@code availability.hasValue()}
 * @param error        present for DENIED, ERROR, UNAVAILABLE and DISABLED (reason)
 * @param asOfMillis   when the data was measured/produced (source clock, epoch ms); 0 when unknown
 * @param revision     monotonic revision of the data set when the source has one, else -1
 * @param source       SERVER, CLIENT or DEMO
 */
public record Result<T>(Availability availability, T value, InspectorError error, long asOfMillis, long revision, Source source) {
    public Result {
        Objects.requireNonNull(availability, "availability");
        Objects.requireNonNull(source, "source");
        if (availability.hasValue() && value == null) throw new IllegalArgumentException(availability + " without a value");
    }

    public static <T> Result<T> available(T value, long asOfMillis, long revision, Source source) {
        return new Result<>(Availability.AVAILABLE, value, null, asOfMillis, revision, source);
    }

    public static <T> Result<T> loading(Source source) { return new Result<>(Availability.LOADING, null, null, 0, -1, source); }

    public static <T> Result<T> unavailable(String reason, Source source) {
        return new Result<>(Availability.UNAVAILABLE, null, InspectorError.of(ErrorCode.NOT_SUPPORTED, reason), 0, -1, source);
    }

    public static <T> Result<T> disabled(String reason, Source source) {
        return new Result<>(Availability.DISABLED, null, InspectorError.of(ErrorCode.NOT_SUPPORTED, reason), 0, -1, source);
    }

    public static <T> Result<T> denied(InspectorError error, Source source) {
        return new Result<>(Availability.DENIED, null, error, 0, -1, source);
    }

    public static <T> Result<T> error(InspectorError error, Source source) {
        return new Result<>(Availability.ERROR, null, error, 0, -1, source);
    }

    /** The same value marked STALE (kept for display after its freshness limit). */
    public Result<T> asStale() {
        return availability == Availability.AVAILABLE ? new Result<>(Availability.STALE, value, error, asOfMillis, revision, source) : this;
    }

    public Optional<T> valueOptional() { return Optional.ofNullable(value); }

    public boolean isDemo() { return source == Source.DEMO; }

    /** Maps the value; availability/error/provenance unchanged. */
    public <R> Result<R> map(Function<? super T, ? extends R> f) {
        return new Result<>(availability, value == null ? null : f.apply(value), error, asOfMillis, revision, source);
    }

    /** A copy without value with the same error (for re-typing an error result). */
    @SuppressWarnings("unchecked")
    public <R> Result<R> withoutValue() {
        if (availability.hasValue()) throw new IllegalStateException("has a value");
        return (Result<R>) this;
    }
}
