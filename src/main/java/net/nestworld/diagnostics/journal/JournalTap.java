package net.nestworld.diagnostics.journal;

import net.minecraft.server.MinecraftServer;
import net.nestworld.module.ItemJournalEvent;
import net.nestworld.module.ItemJournalSink;
import net.nestworld.module.ReportExporter;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiConsumer;

/**
 * One item journal subscription: a bounded queue filled by {@link JournalObservers} and drained by
 * a Core-owned delivery thread into the module's {@link ItemJournalSink}.
 *
 * <pre>
 * Responsibility:
 *   Move observations off game, network and logging threads without ever blocking them.
 * Does:
 *   - offer(): non-blocking; a full queue increments {@code dropped} and returns
 *   - deliver batches of at most 4096 events every 50 ms on "NestWorld item journal"
 * Does NOT:
 *   - retry, persist or reorder; lost events are reported as a count, never invented
 *   - give the module any game object (ItemJournalEvent holds Java values only)
 * Threading:
 *   offer(): any thread. Sink and exporter: delivery thread / reporting mod's I/O thread only.
 * Failure:
 *   sink throws -> subscription closes and the module is failed through callbackFailure;
 *   observers stop with it. Game threads never see the exception.
 * Lifecycle:
 *   Created by ModuleContextImpl.subscribeItemJournal on the server thread; closed by the
 *   ResourceHandle revoke (module quiesce, failure or server stop). One live tap per server.
 * Evidence:
 *   JournalTapSmoke (queue bound, drop count, sink failure closes the tap); live boot on a
 *   dedicated server (docs/contracts/ItemJournal.md).
 * </pre>
 */
public final class JournalTap implements AutoCloseable {
    static final int CAPACITY = 65_536;
    private static final int BATCH = 4096;
    private static final Logger LOGGER = LoggerFactory.getLogger(JournalTap.class);
    private static volatile JournalTap current;

    final MinecraftServer server;
    private final ItemJournalSink sink;
    final ReportExporter exporter;
    private final BiConsumer<String, Throwable> failure;
    private final ArrayBlockingQueue<ItemJournalEvent> queue = new ArrayBlockingQueue<>(CAPACITY);
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicBoolean open = new AtomicBoolean(true);
    private final Thread delivery;
    private JournalObservers observers;

    JournalTap(MinecraftServer server, ItemJournalSink sink, ReportExporter exporter, BiConsumer<String, Throwable> failure) {
        this.server = server;
        this.sink = sink;
        this.exporter = exporter;
        this.failure = failure;
        this.delivery = new Thread(this::deliverLoop, "NestWorld item journal");
        this.delivery.setDaemon(true);
    }

    /** Opens a subscription for {@code server}; null when another one is already live. */
    public static synchronized JournalTap open(MinecraftServer server, ItemJournalSink sink, ReportExporter exporter,
                                               BiConsumer<String, Throwable> failure) {
        if (current != null && current.open.get()) return null;
        JournalTap tap = new JournalTap(server, sink, exporter, failure);
        if (server != null) tap.observers = JournalObservers.start(server, tap);
        tap.delivery.start();
        current = tap;
        return tap;
    }

    static JournalTap current() {
        JournalTap tap = current;
        return tap != null && tap.open.get() ? tap : null;
    }

    boolean isOpen() { return open.get(); }

    /** Never blocks. */
    void offer(ItemJournalEvent event) {
        if (!open.get()) return;
        if (!queue.offer(event)) dropped.incrementAndGet();
    }

    long droppedTotal() { return dropped.get(); }

    private void deliverLoop() {
        List<ItemJournalEvent> batch = new ArrayList<>(BATCH);
        long reported = 0;
        while (open.get()) {
            try {
                ItemJournalEvent first = queue.poll(50, TimeUnit.MILLISECONDS);
                long lost = dropped.get() - reported;
                if (first == null && lost == 0) continue;
                if (first != null) batch.add(first);
                queue.drainTo(batch, BATCH - batch.size());
                reported += lost;
                sink.deliver(List.copyOf(batch), lost);
                batch.clear();
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                return;
            } catch (VirtualMachineError fatal) {
                throw fatal;
            } catch (Throwable error) {
                LOGGER.warn("Item journal sink failed; journal observers stop", error);
                close();
                failure.accept("itemJournal:sink", error);
                return;
            }
        }
    }

    @Override public void close() {
        if (!open.compareAndSet(true, false)) return;
        if (observers != null) observers.close();
        queue.clear();
        delivery.interrupt();
        synchronized (JournalTap.class) {
            if (current == this) current = null;
        }
    }
}
