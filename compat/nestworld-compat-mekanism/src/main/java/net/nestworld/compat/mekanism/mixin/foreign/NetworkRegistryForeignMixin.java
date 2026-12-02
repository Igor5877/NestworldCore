package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.ArrayList;
import mekanism.common.content.network.transmitter.Transmitter;
import mekanism.common.lib.transmitter.DynamicNetwork;
import mekanism.common.lib.transmitter.TransmitterNetworkRegistry;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkTicketLevelUpdatedEvent;
import net.nestworld.compat.mekanism.foreign.FineLocks;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import net.nestworld.compat.mekanism.foreign.ForeignNetworkLock;
import org.spongepowered.asm.mixin.Mixin;

/**
 * MEK-FOREIGN-THREAD-001. global: the whole network tick under G. fine: housekeeping (changed chunks, invalid
 * transmitters, orphans, commits, deferred incompatible-network merges) under S.write; then each network's onUpdate under
 * S.read + its own L1, in the stock order. Registry set mutators from any thread under the registry leaf R.
 */
@SuppressWarnings({"rawtypes", "unchecked"})
@Mixin(value = TransmitterNetworkRegistry.class, remap = false)
public abstract class NetworkRegistryForeignMixin {
    @WrapMethod(method = "onTick(Lnet/minecraftforge/event/TickEvent$ServerTickEvent;)V")
    private void nestworld$onTick(TickEvent.ServerTickEvent event, Operation<Void> original) {
        ForeignGuard.mainThread = Thread.currentThread();
        if (ForeignGuard.FINE) {
            if (event.phase != TickEvent.Phase.END || !event.side.isServer()) return;
            int tag = ForeignGuard.enter(ForeignGuard.P_NET, false);
            try {
                RegistryInvoker self = (RegistryInvoker) this;
                // 0.3.2: WRITE only when there is housekeeping work. The four steps are no-ops on empty inputs (stock code),
                // so skipping them then is the same work; a set filled by another thread right after this check is
                // handled next tick -- the same as an insertion right after the WRITE section in 0.3.1.
                boolean work;
                FineLocks.lockR();
                try {
                    work = FineLocks.mergesPending() || !self.nestworld$invalid().isEmpty() || !self.nestworld$orphans().isEmpty()
                            || !self.nestworld$changedTicketChunks().isEmpty();
                } finally {
                    FineLocks.unlockR();
                }
                work = work || !self.nestworld$networksToChange().isEmpty();
                if (work) {
                    FineLocks.writeLock();
                    try {
                        FineLocks.runDeferredMerges();
                        self.nestworld$handleChangedChunks();
                        self.nestworld$removeInvalidTransmitters();
                        self.nestworld$assignOrphans();
                        self.nestworld$commitChanges();
                    } finally {
                        FineLocks.writeUnlock();
                    }
                } else {
                    FineLocks.writeSkipped.increment();
                }
                FineLocks.readLock();
                try {
                    // stock iterates the set itself; networks are only added/removed under S.write, so a copy is the same sequence
                    for (Object o : new ArrayList<>(self.nestworld$networks())) {
                        DynamicNetwork<?, ?, ?> net = (DynamicNetwork<?, ?, ?>) o;
                        FineLocks.Leaf l = ((ForeignNetworkLock) net).nestworld$l1();
                        int a = FineLocks.acquireL1(l);
                        try { net.onUpdate(); } finally { if (a == 1) FineLocks.releaseL1(l); }
                    }
                } finally {
                    FineLocks.readUnlock();
                }
            } finally {
                ForeignGuard.exit(tag);
            }
            return;
        }
        int t = ForeignGuard.enter(ForeignGuard.P_NET);
        try { original.call(event); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "onTicketLevelChange(Lnet/minecraftforge/event/level/ChunkTicketLevelUpdatedEvent;)V")
    private void nestworld$ticket(ChunkTicketLevelUpdatedEvent event, Operation<Void> original) {
        if (!ForeignGuard.FINE) { original.call(event); return; }
        FineLocks.lockR();
        try { original.call(event); } finally { FineLocks.unlockR(); }
    }

    @WrapMethod(method = "trackTransmitter(Lmekanism/common/content/network/transmitter/Transmitter;)V")
    private static void nestworld$track(Transmitter t, Operation<Void> original) { r(() -> original.call(t)); }

    @WrapMethod(method = "untrackTransmitter(Lmekanism/common/content/network/transmitter/Transmitter;)V")
    private static void nestworld$untrack(Transmitter t, Operation<Void> original) { r(() -> original.call(t)); }

    @WrapMethod(method = "invalidateTransmitter(Lmekanism/common/content/network/transmitter/Transmitter;)V")
    private static void nestworld$invalidate(Transmitter t, Operation<Void> original) { r(() -> original.call(t)); }

    @WrapMethod(method = "registerOrphanTransmitter(Lmekanism/common/content/network/transmitter/Transmitter;)V")
    private static void nestworld$orphan(Transmitter t, Operation<Void> original) { r(() -> original.call(t)); }

    private static void r(Runnable body) {
        if (!ForeignGuard.FINE) { body.run(); return; }
        FineLocks.lockR();
        try { body.run(); } finally { FineLocks.unlockR(); }
    }
}
