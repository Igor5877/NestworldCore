package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import mekanism.api.text.EnumColor;
import mekanism.common.content.network.transmitter.LogisticalTransporterBase;
import mekanism.common.lib.inventory.TransitRequest;
import mekanism.common.tile.TileEntityLogisticalSorter;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;

/** MEK-FOREIGN-THREAD-001: item insertion into a logistical transporter (transit map, PathfinderCache) under the guard. */
@Mixin(value = LogisticalTransporterBase.class, remap = false)
public abstract class TransporterForeignMixin {
    @WrapMethod(method = "insert(Lnet/minecraft/world/level/block/entity/BlockEntity;Lmekanism/common/lib/inventory/TransitRequest;Lmekanism/api/text/EnumColor;ZI)Lmekanism/common/lib/inventory/TransitRequest$TransitResponse;")
    private TransitRequest.TransitResponse nestworld$insert(BlockEntity outputter, TransitRequest request, EnumColor color, boolean doEmit, int min,
                                                            Operation<TransitRequest.TransitResponse> original) {
        if (ForeignGuard.FINE) return ForeignGuard.callTx(ForeignGuard.P_TRANSPORTER, (mekanism.common.content.network.transmitter.Transmitter<?, ?, ?>) (Object) this, () -> original.call(outputter, request, color, doEmit, min));
        int t = ForeignGuard.enter(ForeignGuard.P_TRANSPORTER);
        try { return original.call(outputter, request, color, doEmit, min); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "insertRR(Lmekanism/common/tile/TileEntityLogisticalSorter;Lmekanism/common/lib/inventory/TransitRequest;Lmekanism/api/text/EnumColor;ZI)Lmekanism/common/lib/inventory/TransitRequest$TransitResponse;")
    private TransitRequest.TransitResponse nestworld$insertRR(TileEntityLogisticalSorter outputter, TransitRequest request, EnumColor color, boolean doEmit, int min,
                                                              Operation<TransitRequest.TransitResponse> original) {
        if (ForeignGuard.FINE) return ForeignGuard.callTx(ForeignGuard.P_TRANSPORTER, (mekanism.common.content.network.transmitter.Transmitter<?, ?, ?>) (Object) this, () -> original.call(outputter, request, color, doEmit, min));
        int t = ForeignGuard.enter(ForeignGuard.P_TRANSPORTER);
        try { return original.call(outputter, request, color, doEmit, min); } finally { ForeignGuard.exit(t); }
    }
}
