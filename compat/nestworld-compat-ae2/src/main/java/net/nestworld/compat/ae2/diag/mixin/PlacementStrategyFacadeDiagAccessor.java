package net.nestworld.compat.ae2.diag.mixin;

import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** AE2-NETDIAG-001: the per-key-type placement strategies of a formation plane (read only). */
@Mixin(targets = "appeng.parts.automation.PlacementStrategyFacade", remap = false)
public interface PlacementStrategyFacadeDiagAccessor {
    @Accessor("strategies")
    Map<Object, Object> nw$diagStrategies();
}
