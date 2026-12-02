package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.MekInterplay;
import org.spongepowered.asm.mixin.Mixin;

/** MEK-GUARD interplay census (flag mekInterplayCensus, rig only): Mekanism entries that take S.read + a network L1 in the
 *  Mekanism addon's `fine` mode, entered while this thread holds an AE2 lock (P(G) / ChestGuard local) or services a parked
 *  AE2 worker call. Each such entry is the AE2→Mekanism half of a possible wait-for cycle. */
@Mixin(targets = "mekanism.common.content.network.transmitter.Transmitter", remap = false)
public abstract class MekInterplayCensusMixin {
    @WrapMethod(method = "refreshConnections()V")
    private void nw$mi0(Operation<Void> op) { MekInterplay.entry("Transmitter.refreshConnections"); op.call(); }

    @WrapMethod(method = "refreshConnections(Lnet/minecraft/core/Direction;)V")
    private void nw$mi1(net.minecraft.core.Direction d, Operation<Void> op) { MekInterplay.entry("Transmitter.refreshConnections(side)"); op.call(d); }
}
