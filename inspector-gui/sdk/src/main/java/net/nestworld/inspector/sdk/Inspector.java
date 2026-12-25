package net.nestworld.inspector.sdk;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import net.nestworld.inspector.sdk.api.AccessApi;
import net.nestworld.inspector.sdk.api.ActionsApi;
import net.nestworld.inspector.sdk.api.CommandsApi;
import net.nestworld.inspector.sdk.api.DiagnosticsApi;
import net.nestworld.inspector.sdk.api.KnowledgeApi;
import net.nestworld.inspector.sdk.api.MachinesApi;
import net.nestworld.inspector.sdk.api.RegionsApi;
import net.nestworld.inspector.sdk.api.ServerApi;
import net.nestworld.inspector.sdk.api.SettingsApi;
import net.nestworld.inspector.sdk.api.TasksApi;
import net.nestworld.inspector.sdk.api.WorldApi;
import net.nestworld.inspector.sdk.model.Availability;
import net.nestworld.inspector.sdk.model.ConnectionState;
import net.nestworld.inspector.sdk.model.ErrorCode;
import net.nestworld.inspector.sdk.model.InspectorError;
import net.nestworld.inspector.sdk.model.ProviderInfo;
import net.nestworld.inspector.sdk.model.Result;
import net.nestworld.inspector.sdk.spi.InspectorProvider;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;

/**
 * The one object a GUI uses. Wraps an {@link InspectorProvider} (Demo or Network) and guarantees:
 * <ul>
 *   <li>every future returned here completes, and every subscription callback runs, on the {@code clientThread}
 *       executor given at creation (in the game: {@code Minecraft::execute}); nothing here ever blocks the caller;</li>
 *   <li>an answer produced for an older session (logout, other server/world, permission change) is not delivered: the
 *       future completes with {@code STALE_SESSION} instead and the cache is cleared;</li>
 *   <li>{@code future.cancel(…)} cancels the request (the result is dropped; the server may still process a read);</li>
 *   <li>a small cache of the last result per request ({@link #cached}), marked STALE after {@code staleAfterMillis};</li>
 *   <li>after {@link #close()} nothing is delivered anymore.</li>
 * </ul>
 * Usage: {@code Inspector.create(provider, mc::execute).server().getOverview().thenAccept(r -> …)}.
 */
public final class Inspector implements AutoCloseable {
    private final InspectorProvider provider;
    private final Executor clientThread;
    private final LongSupplier clock;
    private final long staleAfterMillis;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Map<Request<?>, CacheEntry> cache = new LinkedHashMap<>(64, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<Request<?>, CacheEntry> e) { return size() > 256; }
    };
    private final CopyOnWriteArrayList<Consumer<ConnectionState>> sessionListeners = new CopyOnWriteArrayList<>();
    private final CopyOnWriteArrayList<Subscription> subscriptions = new CopyOnWriteArrayList<>();
    private volatile long epoch;

    private record CacheEntry(Result<?> result, long atMillis, long epoch) {}

    private final ServerApi server = new ServerApi(this);
    private final RegionsApi regions = new RegionsApi(this);
    private final MachinesApi machines = new MachinesApi(this);
    private final CommandsApi commands = new CommandsApi(this);
    private final ActionsApi actions = new ActionsApi(this);
    private final SettingsApi settings = new SettingsApi(this);
    private final KnowledgeApi knowledge = new KnowledgeApi(this);
    private final DiagnosticsApi diagnostics = new DiagnosticsApi(this);
    private final AccessApi access = new AccessApi(this);
    private final WorldApi world = new WorldApi(this);
    private final TasksApi tasks = new TasksApi(this);

    private Inspector(InspectorProvider provider, Executor clientThread, LongSupplier clock, long staleAfterMillis) {
        this.provider = Objects.requireNonNull(provider, "provider");
        this.clientThread = Objects.requireNonNull(clientThread, "clientThread");
        this.clock = clock;
        this.staleAfterMillis = staleAfterMillis;
        this.epoch = provider.connection().epoch();
        provider.addSessionListener(this::onSession);
    }

    /** @param clientThread where results are delivered (game: {@code Minecraft.getInstance()::execute}; tests: Runnable::run) */
    public static Inspector create(InspectorProvider provider, Executor clientThread) {
        return new Inspector(provider, clientThread, System::currentTimeMillis, 5_000);
    }

    /** Full control (tests, demo with a controlled clock). */
    public static Inspector create(InspectorProvider provider, Executor clientThread, LongSupplier clock, long staleAfterMillis) {
        return new Inspector(provider, clientThread, clock, staleAfterMillis);
    }

    public ServerApi server() { return server; }

    public RegionsApi regions() { return regions; }

    public MachinesApi machines() { return machines; }

    public CommandsApi commands() { return commands; }

    public ActionsApi actions() { return actions; }

    public SettingsApi settings() { return settings; }

    public KnowledgeApi knowledge() { return knowledge; }

    public DiagnosticsApi diagnostics() { return diagnostics; }

    public AccessApi access() { return access; }

    /** Load map and world objects (INS-024/025). */
    public WorldApi world() { return world; }

    /** Task manager (INS-034). */
    public TasksApi tasks() { return tasks; }

    public ProviderInfo info() { return provider.info(); }

    /** True for the DemoProvider: a GUI must show a clear DEMO marker. */
    public boolean isDemo() { return provider.info().demo(); }

    public ConnectionState connection() { return provider.connection(); }

    /** Session changes (delivered on the client thread). */
    public Subscription onSessionChange(Consumer<ConnectionState> listener) {
        sessionListeners.add(listener);
        return new Subscription() {
            volatile boolean c;

            @Override
            public void close() { c = true; sessionListeners.remove(listener); }

            @Override
            public boolean isClosed() { return c; }
        };
    }

    private void onSession(ConnectionState s) {
        synchronized (cache) {
            epoch = s.epoch();
            cache.clear();
        }
        if (closed.get()) return;
        for (Consumer<ConnectionState> l : sessionListeners) clientThread.execute(() -> { if (!closed.get()) l.accept(s); });
    }

    /**
     * Generic request (the typed APIs call this). The returned future completes on the client thread; cancelling it
     * drops the answer.
     */
    public <T> CompletableFuture<Result<T>> request(Request<T> request) {
        CompletableFuture<Result<T>> out = new CompletableFuture<>();
        if (closed.get()) {
            out.complete(Result.error(InspectorError.of(ErrorCode.DISCONNECTED, "inspector closed"), provider.info().demo()
                    ? net.nestworld.inspector.sdk.model.Source.DEMO : net.nestworld.inspector.sdk.model.Source.SERVER));
            return out;
        }
        long startEpoch = provider.connection().epoch();
        CompletableFuture<Result<T>> src;
        try {
            src = provider.request(request);
        } catch (RuntimeException e) {
            src = CompletableFuture.failedFuture(e);
        }
        final CompletableFuture<Result<T>> upstream = src;
        out.whenComplete((r, t) -> { if (out.isCancelled()) upstream.cancel(false); });
        upstream.whenComplete((r, t) -> clientThread.execute(() -> {
            if (out.isDone() || closed.get()) return;
            Result<T> res;
            if (t != null) {
                res = Result.error(InspectorError.of(t instanceof java.util.concurrent.CancellationException ? ErrorCode.CANCELLED
                        : ErrorCode.SERVER_ERROR, String.valueOf(t)), sourceOfProvider());
            } else if (provider.connection().epoch() != startEpoch) {
                res = Result.error(InspectorError.of(ErrorCode.STALE_SESSION, "session changed before the answer arrived"), sourceOfProvider());
            } else {
                res = r;
                if (r != null && r.availability() == Availability.AVAILABLE) {
                    synchronized (cache) {
                        cache.put(request, new CacheEntry(r, clock.getAsLong(), startEpoch));
                    }
                }
            }
            out.complete(res);
        }));
        return out;
    }

    private net.nestworld.inspector.sdk.model.Source sourceOfProvider() {
        return provider.info().demo() ? net.nestworld.inspector.sdk.model.Source.DEMO : net.nestworld.inspector.sdk.model.Source.SERVER;
    }

    /**
     * Last AVAILABLE result of this request in the current session, without asking the source (for rendering a frame
     * without blocking). STALE when older than {@code staleAfterMillis}. Empty after a session change.
     */
    @SuppressWarnings("unchecked")
    public <T> Optional<Result<T>> cached(Request<T> request) {
        synchronized (cache) {
            CacheEntry e = cache.get(request);
            if (e == null || e.epoch != provider.connection().epoch()) return Optional.empty();
            Result<T> r = (Result<T>) e.result;
            return Optional.of(clock.getAsLong() - e.atMillis > staleAfterMillis ? r.asStale() : r);
        }
    }

    /** Generic subscription; callbacks on the client thread; {@code close()} stops delivery immediately. */
    public <T> Subscription subscribe(Request<T> request, Consumer<Result<T>> callback) {
        AtomicBoolean subClosed = new AtomicBoolean();
        Subscription[] inner = new Subscription[1];
        Subscription handle = new Subscription() {
            @Override
            public void close() {
                if (subClosed.compareAndSet(false, true)) {
                    subscriptions.remove(this);
                    if (inner[0] != null) inner[0].close();
                }
            }

            @Override
            public boolean isClosed() { return subClosed.get(); }
        };
        if (closed.get()) {
            subClosed.set(true);
            return handle;
        }
        subscriptions.add(handle);
        inner[0] = provider.subscribe(request, r -> clientThread.execute(() -> {
            if (subClosed.get() || closed.get()) return;
            if (r != null && r.availability() == Availability.AVAILABLE) {
                synchronized (cache) { cache.put(request, new CacheEntry(r, clock.getAsLong(), provider.connection().epoch())); }
            }
            callback.accept(r);
        }));
        if (subClosed.get()) inner[0].close();
        return handle;
    }

    /** Number of open subscriptions made through this object (for leak checks in tests). */
    public int openSubscriptions() { return subscriptions.size(); }

    /** Closes all subscriptions and the provider. */
    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) return;
        for (Subscription s : subscriptions) s.close();
        subscriptions.clear();
        sessionListeners.clear();
        synchronized (cache) { cache.clear(); }
        provider.close();
    }
}
