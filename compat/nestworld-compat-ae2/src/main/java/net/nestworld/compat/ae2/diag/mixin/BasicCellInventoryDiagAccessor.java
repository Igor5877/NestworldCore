package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.stacks.AEKey;
import appeng.me.cells.BasicCellInventory;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** AE2-NETDIAG-001 (0.9.10): a basic cell's loaded amounts map (null until AE2 loads it); read only, never loads it. */
@Mixin(value = BasicCellInventory.class, remap = false)
public interface BasicCellInventoryDiagAccessor {
    @Accessor("storedAmounts")
    Object2LongMap<AEKey> nw$diagStoredAmounts();
}
