package net.nestworld.inspector.client;

/** Renderer-thread state. Only the last camera pose is eligible for a single submission per frame. */
public final class OverlayPass<T> {
    private T pending;
    private boolean submitted;

    public void reset() {
        pending = null;
        submitted = false;
    }

    public void capture(T pose) {
        if (!submitted) pending = pose;
    }

    public T take() {
        T value = pending;
        pending = null;
        if (value != null) submitted = true;
        return value;
    }
}
