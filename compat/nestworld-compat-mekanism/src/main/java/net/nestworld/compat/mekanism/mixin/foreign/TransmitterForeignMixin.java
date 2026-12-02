package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import mekanism.common.content.network.transmitter.Transmitter;
import net.minecraft.core.Direction;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;

/** MEK-FOREIGN-THREAD-001 path 1: connection refresh (writes connection state, acceptor caches, may merge networks). */
@Mixin(value = Transmitter.class, remap = false)
public abstract class TransmitterForeignMixin implements net.nestworld.compat.mekanism.foreign.ForeignLeafHolder {
    @org.spongepowered.asm.mixin.Unique private final net.nestworld.compat.mekanism.foreign.FineLocks.Leaf nestworld$leaf = net.nestworld.compat.mekanism.foreign.FineLocks.newLeaf("transmitter");

    @Override public net.nestworld.compat.mekanism.foreign.FineLocks.Leaf nestworld$leaf() { return nestworld$leaf; }

    @WrapMethod(method = "refreshConnections()V")
    private void nestworld$refreshAll(Operation<Void> original) {
        Transmitter<?, ?, ?> me = (Transmitter<?, ?, ?>) (Object) this;
        if (ForeignGuard.FINE) { ForeignGuard.runTx(ForeignGuard.P_REFRESH, me, true, () -> { ForeignGuard.refreshSeen(me.hasTransmitterNetwork()); original.call(); }); return; }
        ForeignGuard.refreshSeen(((Transmitter<?, ?, ?>) (Object) this).hasTransmitterNetwork());
        int t = ForeignGuard.enter(ForeignGuard.P_REFRESH);
        try { original.call(); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "refreshConnections(Lnet/minecraft/core/Direction;)V")
    private void nestworld$refreshSide(Direction side, Operation<Void> original) {
        Transmitter<?, ?, ?> me = (Transmitter<?, ?, ?>) (Object) this;
        if (ForeignGuard.FINE) { ForeignGuard.runTx(ForeignGuard.P_REFRESH, me, true, () -> { ForeignGuard.refreshSeen(me.hasTransmitterNetwork());
            if (!net.nestworld.compat.mekanism.foreign.RefreshFast.tryFast(me, side, () -> original.call(side))) original.call(side); }); return; }
        ForeignGuard.refreshSeen(((Transmitter<?, ?, ?>) (Object) this).hasTransmitterNetwork());
        int t = ForeignGuard.enter(ForeignGuard.P_REFRESH);
        try { original.call(side); } finally { ForeignGuard.exit(t); }
    }
}
