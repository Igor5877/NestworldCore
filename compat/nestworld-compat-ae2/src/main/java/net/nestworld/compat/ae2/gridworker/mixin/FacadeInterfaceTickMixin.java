package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.api.networking.IGridNode;
import appeng.api.networking.ticking.TickRateModulation;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.ChestGuard;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;

/** AE2-UNPIN-001 interfaceLocalLocks: the interface device tick holds the interface's own lock for its whole duration
 *  (lock order P(G) → interface lock; foreign accessors take the interface lock only). Gated with the Facade* mixins. */
@Mixin(targets = "appeng.helpers.InterfaceLogic$Ticker", remap = false)
public abstract class FacadeInterfaceTickMixin {
    @Shadow @Final appeng.helpers.InterfaceLogic this$0;

    @WrapMethod(method = "tickingRequest")
    private TickRateModulation nw$ifaceTick(IGridNode node, int ticksSinceLastCall, Operation<TickRateModulation> op) {
        if (!ChestGuard.LOCAL_IFACE) return op.call(node, ticksSinceLastCall);
        ChestGuard.beginInterfaceTick(this$0);
        try { return op.call(node, ticksSinceLastCall); } finally { ChestGuard.endScope(); }
    }
}
