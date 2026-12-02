package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.List;
import java.util.Set;
import mekanism.common.content.network.InventoryNetwork;
import mekanism.common.content.network.transmitter.LogisticalTransporterBase;
import mekanism.common.content.transporter.PathfinderCache;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.nestworld.compat.mekanism.foreign.FineLocks;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;

/** MEK-FOREIGN-THREAD-001 fine mode: PathfinderCache statics (shared by all transporter networks) under the leaf P. */
@Mixin(value = PathfinderCache.class, remap = false)
public abstract class PathfinderCacheForeignMixin {
    @WrapMethod(method = "getCache(Lmekanism/common/content/network/transmitter/LogisticalTransporterBase;Lnet/minecraft/core/BlockPos;Ljava/util/Set;)Lmekanism/common/content/transporter/PathfinderCache$CachedPath;")
    private static PathfinderCache.CachedPath nestworld$get(LogisticalTransporterBase start, BlockPos end, Set<Direction> sides, Operation<PathfinderCache.CachedPath> original) {
        if (!ForeignGuard.FINE) return original.call(start, end, sides);
        FineLocks.lockP();
        try { return original.call(start, end, sides); } finally { FineLocks.unlockP(); }
    }

    @WrapMethod(method = "addCachedPath(Lmekanism/common/content/network/transmitter/LogisticalTransporterBase;Lmekanism/common/content/transporter/PathfinderCache$PathData;Ljava/util/List;D)V")
    private static void nestworld$add(LogisticalTransporterBase start, PathfinderCache.PathData data, List<BlockPos> path, double cost, Operation<Void> original) {
        if (!ForeignGuard.FINE) { original.call(start, data, path, cost); return; }
        FineLocks.lockP();
        try { original.call(start, data, path, cost); } finally { FineLocks.unlockP(); }
    }

    @WrapMethod(method = "onChanged([Lmekanism/common/content/network/InventoryNetwork;)V")
    private static void nestworld$changed(InventoryNetwork[] nets, Operation<Void> original) {
        if (!ForeignGuard.FINE) { original.call((Object) nets); return; }
        FineLocks.lockP();
        try { original.call((Object) nets); } finally { FineLocks.unlockP(); }
    }
}
