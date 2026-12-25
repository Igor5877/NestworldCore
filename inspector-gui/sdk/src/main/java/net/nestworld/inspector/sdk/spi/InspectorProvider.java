package net.nestworld.inspector.sdk.spi;

import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.model.ConnectionState;
import net.nestworld.inspector.sdk.model.ProviderInfo;
import net.nestworld.inspector.sdk.model.Result;

/**
 * A data source for the Inspector: {@code DemoProvider} (local, invented data) or {@code NetworkProvider} (a NestWorld
 * server). GUIs do not call this directly — they use {@link net.nestworld.inspector.sdk.Inspector}, which adds client
 * thread delivery, cache, cancellation and stale-session filtering on top.
 *
 * <p>Contract for implementations:
 * <ul>
 *   <li>never block the caller; complete futures / call listeners from any thread;</li>
 *   <li>a section the source does not serve answers {@code UNAVAILABLE} with a reason — never invented data;</li>
 *   <li>bump {@link ConnectionState#epoch()} and notify session listeners on logout, server/world change and
 *       permission change, and stop emitting data of the old session;</li>
 *   <li>re-check permissions per request (network: the server does; demo: the demo profile).</li>
 * </ul>
 */
public interface InspectorProvider extends AutoCloseable {
    ProviderInfo info();

    ConnectionState connection();

    <T> CompletableFuture<Result<T>> request(Request<T> request);

    /**
     * Continuous updates. Supported for Overview, RegionList, ActiveIssues, Access, Tree; others answer one UNAVAILABLE
     * result and the subscription stays open (closed by the caller).
     */
    <T> Subscription subscribe(Request<T> request, Consumer<Result<T>> listener);

    /** Called on every session change (any thread). */
    void addSessionListener(Consumer<ConnectionState> listener);

    @Override
    void close();
}
