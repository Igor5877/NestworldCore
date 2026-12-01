package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.api.networking.IGridNode;
import appeng.parts.p2p.P2PTunnelPart;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.nbt.CompoundTag;
import net.nestworld.compat.ae2.glue.P2PLane;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** AE2-UNPIN-001 CHEM-P2P-LANE: every P2PService map mutation holds the service's lane lock (see {@link P2PLane}). */
@Mixin(value = appeng.me.service.P2PService.class, remap = false)
public abstract class P2PServiceLaneMixin implements P2PLane.Holder {
    @Unique private final ReentrantLock nw$lane = P2PLane.newLock();

    @Override public ReentrantLock nw$lane() { return nw$lane; }

    @WrapMethod(method = "addNode")
    private void nw$add(IGridNode node, CompoundTag saved, Operation<Void> op) {
        nw$lane.lock(); try { op.call(node, saved); } finally { nw$lane.unlock(); }
    }

    @WrapMethod(method = "removeNode")
    private void nw$remove(IGridNode node, Operation<Void> op) {
        nw$lane.lock(); try { op.call(node); } finally { nw$lane.unlock(); }
    }

    @WrapMethod(method = "updateFreq")
    private void nw$freq(P2PTunnelPart t, short f, Operation<Void> op) {
        nw$lane.lock(); try { op.call(t, f); } finally { nw$lane.unlock(); }
    }
}
