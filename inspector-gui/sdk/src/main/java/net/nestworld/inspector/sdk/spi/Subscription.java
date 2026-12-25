package net.nestworld.inspector.sdk.spi;

/** Handle of a subscription. {@link #close()} is idempotent; no callback is delivered after it returns. */
public interface Subscription extends AutoCloseable {
    @Override
    void close();

    boolean isClosed();
}
