package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.api.config.PowerUnits;
import appeng.parts.p2p.P2PTunnelPart;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.P2PLane;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 CHEM-P2P-LANE: tunnel tax of an op outside P(G) of a worker-owned grid is debited at its next phase. */
@Mixin(value = P2PTunnelPart.class, remap = false)
public abstract class P2PTunnelTaxDeferMixin {
    @WrapMethod(method = "queueTunnelDrain")
    private void nw$tax(PowerUnits unit, double f, Operation<Void> op) {
        var grid = ((P2PTunnelPart<?>) (Object) this).getMainNode().getGrid();
        if (grid != null && P2PLane.deferTax(grid, unit.convertTo(PowerUnits.AE, f * 0.05D))) return;   // AE2 15.4: 5 % of f
        op.call(unit, f);
    }
}
