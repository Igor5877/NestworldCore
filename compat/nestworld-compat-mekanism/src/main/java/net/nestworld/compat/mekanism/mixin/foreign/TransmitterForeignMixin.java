package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import mekanism.common.content.network.transmitter.Transmitter;
import net.minecraft.core.Direction;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;

/** MEK-FOREIGN-THREAD-001 path 1: connection refresh (writes connection state, acceptor caches, may merge networks). */
@Mixin(value = Transmitter.class, remap = false)
public abstract class TransmitterForeignMixin {
    @WrapMethod(method = "refreshConnections()V")
    private void nestworld$refreshAll(Operation<Void> original) {
        ForeignGuard.refreshSeen(((Transmitter<?, ?, ?>) (Object) this).hasTransmitterNetwork());
        int t = ForeignGuard.enter(ForeignGuard.P_REFRESH);
        try { original.call(); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "refreshConnections(Lnet/minecraft/core/Direction;)V")
    private void nestworld$refreshSide(Direction side, Operation<Void> original) {
        ForeignGuard.refreshSeen(((Transmitter<?, ?, ?>) (Object) this).hasTransmitterNetwork());
        int t = ForeignGuard.enter(ForeignGuard.P_REFRESH);
        try { original.call(side); } finally { ForeignGuard.exit(t); }
    }
}
