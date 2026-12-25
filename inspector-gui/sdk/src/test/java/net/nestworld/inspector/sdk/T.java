package net.nestworld.inspector.sdk;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Test helpers. */
final class T {
    private T() {}

    static <X> X get(CompletableFuture<X> f) {
        try {
            return f.get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError("future did not complete: " + e, e);
        }
    }

    static void waitFor(BooleanSupplier c, String what) {
        long end = System.currentTimeMillis() + 10_000;
        while (!c.getAsBoolean()) {
            if (System.currentTimeMillis() > end) throw new AssertionError("timeout waiting for " + what);
            try { Thread.sleep(5); } catch (InterruptedException e) { throw new AssertionError(e); }
        }
    }
}
