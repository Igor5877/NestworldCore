package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.MekInterplay;
import org.spongepowered.asm.mixin.Mixin;

/** MEK-GUARD interplay census (flag mekInterplayCensus, rig only): logistical transporter inserts (S.read + L1, blocking). */
@Mixin(targets = "mekanism.common.content.network.transmitter.LogisticalTransporterBase", remap = false)
public abstract class MekInterplayTransporterMixin {
    @WrapMethod(method = "insert(Lnet/minecraft/world/level/block/entity/BlockEntity;Lmekanism/common/lib/inventory/TransitRequest;Lmekanism/api/text/EnumColor;ZI)Lmekanism/common/lib/inventory/TransitRequest$TransitResponse;")
    private mekanism.common.lib.inventory.TransitRequest.TransitResponse nw$mt0(net.minecraft.world.level.block.entity.BlockEntity be, mekanism.common.lib.inventory.TransitRequest req, mekanism.api.text.EnumColor color, boolean emit, int min, Operation<mekanism.common.lib.inventory.TransitRequest.TransitResponse> op) {
        MekInterplay.entry("LogisticalTransporterBase.insert");
        return op.call(be, req, color, emit, min);
    }

    @WrapMethod(method = "insertRR(Lmekanism/common/tile/TileEntityLogisticalSorter;Lmekanism/common/lib/inventory/TransitRequest;Lmekanism/api/text/EnumColor;ZI)Lmekanism/common/lib/inventory/TransitRequest$TransitResponse;")
    private mekanism.common.lib.inventory.TransitRequest.TransitResponse nw$mt1(mekanism.common.tile.TileEntityLogisticalSorter sorter, mekanism.common.lib.inventory.TransitRequest req, mekanism.api.text.EnumColor color, boolean emit, int min, Operation<mekanism.common.lib.inventory.TransitRequest.TransitResponse> op) {
        MekInterplay.entry("LogisticalTransporterBase.insertRR");
        return op.call(sorter, req, color, emit, min);
    }
}
