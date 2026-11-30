package net.nestworld.compat.ae2.mixin;

import appeng.api.networking.IGridNode;
import appeng.me.service.TickManagerService;
import appeng.me.service.helpers.TickTracker;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(value = TickManagerService.class, remap = false)
public interface TickManagerServiceInvoker {
    @Invoker("addToQueue")
    void nw$addToQueue(IGridNode node, TickTracker tt);

    /** AE2-UNPIN-001 async MAIN device service: AE2's own device-tick call (exception wrapping included). */
    @Invoker("unsafeTickingRequest")
    appeng.api.networking.ticking.TickRateModulation nw$unsafeTickingRequest(TickTracker tt, int diff);
}
