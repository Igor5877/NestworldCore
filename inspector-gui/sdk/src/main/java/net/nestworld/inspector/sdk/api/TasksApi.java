package net.nestworld.inspector.sdk.api;

import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.model.Page;
import net.nestworld.inspector.sdk.model.Result;
import net.nestworld.inspector.sdk.spi.Request;
import net.nestworld.inspector.sdk.spi.Subscription;
import net.nestworld.inspector.sdk.world.ExecutorInfo;
import net.nestworld.inspector.sdk.world.TaskInfo;
import net.nestworld.inspector.sdk.world.TaskQuery;

/** Task manager (INS-034): executors and tasks. View only in P0; administrator right VIEW_EXECUTORS. */
public final class TasksApi {
    private final Inspector in;

    public TasksApi(Inspector in) { this.in = in; }

    public CompletableFuture<Result<List<ExecutorInfo>>> executors() { return in.request(new Request.Executors()); }

    public Subscription subscribeExecutors(Consumer<Result<List<ExecutorInfo>>> callback) { return in.subscribe(new Request.Executors(), callback); }

    public CompletableFuture<Result<Page<TaskInfo>>> tasks(TaskQuery query) { return in.request(new Request.Tasks(query)); }

    // ---- SDK 0.3.0 (INS-009 threads / MAIN-DEPS; executors() is served from the same threads section)

    public CompletableFuture<Result<net.nestworld.inspector.sdk.model.ThreadsSnapshot>> threads() { return in.request(new Request.Threads()); }

    public Subscription subscribeThreads(Consumer<Result<net.nestworld.inspector.sdk.model.ThreadsSnapshot>> callback) {
        return in.subscribe(new Request.Threads(), callback);
    }

    public CompletableFuture<Result<net.nestworld.inspector.sdk.model.MainDepsSummary>> mainDeps() { return in.request(new Request.MainDepsOverview()); }

    public CompletableFuture<Result<net.nestworld.inspector.sdk.model.DependencyGraph>> mainDepsGraph(int page, int size) {
        return in.request(new Request.MainDepsGraph(page, size));
    }
}
