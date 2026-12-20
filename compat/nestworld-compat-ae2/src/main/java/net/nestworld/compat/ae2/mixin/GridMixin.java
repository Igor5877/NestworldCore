package net.nestworld.compat.ae2.mixin;

import static net.nestworld.compat.ae2.glue.Ae2Compat.KERNEL;

import appeng.me.Grid;
import appeng.me.GridNode;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.Supplier;
import net.minecraft.world.level.Level;
import net.nestworld.compat.ae2.glue.GridCensus;
import net.nestworld.compat.ae2.glue.GridPhaseGate;
import net.nestworld.compat.ae2.glue.GridStaging;
import net.nestworld.compat.ae2.glue.NwGrid;
import net.nestworld.compat.ae2.glue.NwGridBound;
import net.nestworld.compat.ae2.glue.NwTickManager;
import net.nestworld.compat.ae2.glue.Specs;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Grid: the GRID-PHASE gate P(G) (phase XOR structural topology), the outer Grid.on*Tick phase
 * boundary (so every IGridServiceProvider, addons included, is covered), and grid back-references.
 */
@Mixin(value = Grid.class, remap = false)
public abstract class GridMixin implements NwGrid {
    @Unique private final ReentrantLock nw$p = new net.nestworld.compat.ae2.glue.LeafLocks.Lock(true);   // LEAF-LOCKS
    @Unique private int nw$phaseDepth;
    @Unique private final GridStaging nw$staging = new GridStaging();
    @Unique private volatile String nw$lastPhaseThread;
    @Unique private volatile long nw$lastPhaseMillis;
    @Unique private volatile Object nw$listSnap;
    @Unique private volatile int nw$listDemand = Integer.MIN_VALUE;
    @org.spongepowered.asm.mixin.Shadow @org.spongepowered.asm.mixin.Final private appeng.me.helpers.GridServiceContainer services;

    @Override
    public Object[] nw$levelEndServices() {
        return services.levelEndtickServices();
    }

    @Override
    public Object[] nw$levelStartServices() {
        return services.levelStartTickServices();
    }

    @Override
    public Object nw$listSnapshot() {
        return nw$listSnap;
    }

    @Override
    public void nw$listSnapshot(Object snapshot) {
        nw$listSnap = snapshot;
    }

    @Override
    public int nw$listDemandTick() {
        return nw$listDemand;
    }

    @Override
    public void nw$listDemandTick(int tick) {
        nw$listDemand = tick;
    }

    @Override
    public String nw$lastPhaseThread() {
        return nw$lastPhaseThread;
    }

    @Override
    public long nw$lastPhaseMillis() {
        return nw$lastPhaseMillis;
    }

    @Override
    public void nw$lastPhase(String thread, long millis) {
        nw$lastPhaseThread = thread;
        nw$lastPhaseMillis = millis;
    }

    @Override
    public ReentrantLock nw$p() {
        return nw$p;
    }

    /** 0.10.10 topology generation (GridOwnership / GridWorker caches; a replaced node is a new generation). */
    @Unique private volatile long nw$topoGen;

    @Override
    public long nw$topoGen() {
        return nw$topoGen;
    }

    @Inject(method = "add", at = @At("HEAD"))
    private void nw$genAdd(GridNode node, net.minecraft.nbt.CompoundTag saved, CallbackInfo ci) {
        nw$topoGen++;
    }

    @Inject(method = "remove", at = @At("HEAD"))
    private void nw$genRemove(GridNode node, CallbackInfo ci) {
        nw$topoGen++;
    }

    @Override
    public int nw$phaseDepth() {
        return nw$phaseDepth;
    }

    @Override
    public void nw$phaseDepth(int depth) {
        nw$phaseDepth = depth;
    }

    @Override
    public GridStaging nw$staging() {
        return nw$staging;
    }

    /** Services AE2 constructs without a grid get a back-reference (T1/T2 and staging resolve through it). */
    @Inject(method = "<init>", at = @At("RETURN"))
    private void nw$bind(GridNode center, CallbackInfo ci) {
        Grid self = (Grid) (Object) this;
        ((NwTickManager) self.getTickManager()).nw$setGrid(self);
        Object storage = self.getStorageService(), crafting = self.getCraftingService();
        ((NwGridBound) storage).nw$bindGrid(self);
        ((NwGridBound) ((StorageServiceAccessor) storage).nw$interestManager()).nw$bindGrid(self);
        ((NwGridBound) crafting).nw$bindGrid(self);
        // AE2-GRID-DOMAIN-001 G1: NetworkStorage knows its grid for P(G) ingress (mixin present only with the worker on)
        if (self.getStorageService().getInventory() instanceof NwGridBound ns) ns.nw$bindGrid(self);
        ((NwGridBound) ((CraftingServiceAccessor) crafting).nw$interestManager()).nw$bindGrid(self);
    }

    // ---------------------------------------------------------------- phases (main)

    @WrapMethod(method = "onServerStartTick")
    private void nw$serverStart(Operation<Void> op) {
        Grid self = (Grid) (Object) this;
        net.nestworld.compat.ae2.glue.AsyncMainDevices.drainOnMain();   // AE2-UNPIN-001: MAIN service point
        if (nw$startOnWorker(self, null, () -> op.call())) return;
        if (!net.nestworld.compat.ae2.glue.GridWorker.inlineConcurrently(self))
            net.nestworld.compat.ae2.glue.GridWorker.awaitAll();   // AE2-GRID-DOMAIN-001: previous tick's phases first
        GridPhaseGate.phase(self, false, () -> op.call());
    }

    @WrapMethod(method = "onLevelStartTick")
    private void nw$levelStart(Level level, Operation<Void> op) {
        Grid self = (Grid) (Object) this;
        net.nestworld.compat.ae2.glue.AsyncMainDevices.drainOnMain();   // AE2-UNPIN-001: MAIN service point
        if (nw$startOnWorker(self, level, () -> op.call(level))) return;
        if (!net.nestworld.compat.ae2.glue.GridWorker.inlineConcurrently(self)) net.nestworld.compat.ae2.glue.GridWorker.awaitAll();
        GridPhaseGate.phase(self, false, () -> op.call(level));
    }

    /** MVP-001 overlapStart: the unchanged START phase on the domain (FIFO), MAIN does not wait. false ⇒ inline as before. */
    private static boolean nw$startOnWorker(Grid self, Level level, Runnable call) {
        if (!net.nestworld.compat.ae2.glue.GridWorker.OVERLAP_START) return false;
        Runnable body = () -> {
            net.nestworld.compat.ae2.glue.MainService.enter(self);
            try {
                GridPhaseGate.phase(self, false, () -> { call.run(); return null; });
            } finally {
                net.nestworld.compat.ae2.glue.MainService.exit();
            }
        };
        // APPFLUX-COALESCE: a level START phase may be held with the END phases around it (same FIFO order)
        if (!(level != null ? net.nestworld.compat.ae2.glue.GridWorker.submitLevelStart(self, level, body)
                : net.nestworld.compat.ae2.glue.GridWorker.submit(self, body))) return false;
        net.nestworld.compat.ae2.glue.GridWorker.startSubmitted.increment();
        return true;
    }

    @WrapMethod(method = "onLevelEndTick")
    private void nw$levelEnd(Level level, Operation<Void> op) {
        Grid self = (Grid) (Object) this;
        net.nestworld.compat.ae2.glue.AsyncMainDevices.drainOnMain();   // AE2-UNPIN-001: MAIN service point
        Runnable body = () -> {
            long t0 = GridCensus.on ? System.nanoTime() : 0;
            boolean worker = net.nestworld.compat.ae2.glue.GridWorker.isWorkerThread();
            if (worker) net.nestworld.compat.ae2.glue.MainService.enter(self);
            try {
                GridPhaseGate.phase(self, false, () -> {
                    // APPFLUX-COALESCE: a distribution-only phase found nothing queued at its start (DistBatch.atPhaseStart)
                    if (worker && !net.nestworld.compat.ae2.glue.DistBatch.quietPhase(self))
                        net.nestworld.compat.ae2.glue.BusTransit.drainOwnedGrid(self, level.getServer().getTickCount());
                    return op.call(level);
                });
            } finally {
                if (worker) net.nestworld.compat.ae2.glue.MainService.exit();
            }
            if (t0 != 0) GridCensus.record(self, false, System.nanoTime() - t0);
        };
        net.nestworld.compat.ae2.glue.GridWorker.endOfTickBarrier();   // MVP-001 overlapStart: one barrier per tick
        // AE2-GRID-DOMAIN-001 G1: eligible grid ⇒ the unchanged phase runs on the Core "ae2" domain (FIFO);
        // APPFLUX-COALESCE: consecutive owned END phases may be handed over as one job (same order)
        if (!net.nestworld.compat.ae2.glue.GridWorker.submitLevelEnd(self, level, body)) {
            if (!net.nestworld.compat.ae2.glue.GridWorker.inlineConcurrently(self))
                net.nestworld.compat.ae2.glue.GridWorker.awaitAll();   // AE2 never ticks two grids at once (shared hosts)
            body.run();
        }
    }

    /** Server END runs Storage/Crafting phases: staged service mutations are drained first (the cut). */
    @WrapMethod(method = "onServerEndTick")
    private void nw$serverEnd(Operation<Void> op) {
        Grid self = (Grid) (Object) this;
        Runnable body = () -> {
            long t0 = GridCensus.on ? System.nanoTime() : 0;
            boolean worker = net.nestworld.compat.ae2.glue.GridWorker.isWorkerThread();
            if (worker) net.nestworld.compat.ae2.glue.MainService.enter(self);
            try {
                GridPhaseGate.phase(self, true, () -> {
                    if (worker) {
                        var srv = net.minecraftforge.server.ServerLifecycleHooks.getCurrentServer();
                        if (srv != null) net.nestworld.compat.ae2.glue.BusTransit.drainOwnedGrid(self, srv.getTickCount());
                    }
                    Object r = op.call();
                    // TERMINAL-SNAPSHOT: the grid's last phase of the tick publishes the listing an open terminal reads
                    if (worker) net.nestworld.compat.ae2.glue.TerminalSnapshot.publish(self);
                    return r;
                });
            } finally {
                if (worker) net.nestworld.compat.ae2.glue.MainService.exit();
            }
            if (t0 != 0) GridCensus.record(self, true, System.nanoTime() - t0);
        };
        net.nestworld.compat.ae2.glue.GridWorker.endOfTickBarrier();
        if (!net.nestworld.compat.ae2.glue.GridWorker.submit(self, body)) {
            if (!net.nestworld.compat.ae2.glue.GridWorker.inlineConcurrently(self))
                net.nestworld.compat.ae2.glue.GridWorker.awaitAll();   // AE2 never ticks two grids at once (shared hosts)
            body.run();
        }
    }

    // ---------------------------------------------------------------- topology (G1)

    /** G1: grid creation (P → T0 → domains; the centre's current grid, if any, is part of the move). */
    @WrapMethod(method = "create")
    private static Grid nw$create(GridNode center, Operation<Grid> op) {
        Supplier<List<Grid>> grids = () -> {
            List<Grid> l = new ArrayList<>();
            l.add(Specs.myGrid(center));
            return l;
        };
        return GridPhaseGate.topology(grids, () -> KERNEL.guardedStrictUnchecked(Specs.topology(grids), () -> op.call(center)));
    }
}
