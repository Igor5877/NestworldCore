package net.nestworld.compat.ae2.diag.mixin;

import appeng.parts.automation.ItemPlacementStrategy;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** AE2-NETDIAG-001: the item placement strategy's target and its sticky "blocked" flag (read only). */
@Mixin(value = ItemPlacementStrategy.class, remap = false)
public interface ItemPlacementStrategyDiagAccessor {
    @Accessor("blocked")
    boolean nw$diagBlocked();

    @Accessor("pos")
    BlockPos nw$diagPos();

    @Accessor("level")
    ServerLevel nw$diagLevel();
}
