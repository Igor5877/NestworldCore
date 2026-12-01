package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.behaviors.PickupSink;
import appeng.api.networking.energy.IEnergySource;
import appeng.parts.automation.ItemPickupStrategy;
import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import net.nestworld.compat.ae2.glue.DiagJournal;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * AE2-NETDIAG-001 (0.9.10): ANNIHILATION_INSERT — an annihilation plane broke a block and inserted its drops into the
 * network (HEAD/RETURN of completePickup and of the per-stack storeItemStack insert). Observation only, never cancels.
 */
@Mixin(value = ItemPickupStrategy.class, remap = false)
public abstract class ItemPickupStrategyDiagMixin {
    @Shadow @Final private ServerLevel level;
    @Shadow @Final private BlockPos pos;
    @Shadow @Final private Direction side;

    @Inject(method = "completePickup", at = @At("HEAD"))
    private void nw$diagPickupHead(IEnergySource energySource, PickupSink sink, List<ItemStack> items, float requiredPower,
                                   BlockState blockState, CallbackInfo ci) {
        DiagJournal.annihilationHead(level, pos, side, blockState, items);
    }

    @Inject(method = "completePickup", at = @At("RETURN"))
    private void nw$diagPickupReturn(IEnergySource energySource, PickupSink sink, List<ItemStack> items, float requiredPower,
                                     BlockState blockState, CallbackInfo ci) {
        DiagJournal.annihilationEnd();
    }

    @Inject(method = "storeItemStack", at = @At("HEAD"))
    private void nw$diagStoreHead(PickupSink sink, ItemStack item, CallbackInfoReturnable<Integer> cir) {
        DiagJournal.annihilationStoreHead(item);
    }

    @Inject(method = "storeItemStack", at = @At("RETURN"))
    private void nw$diagStoreReturn(PickupSink sink, ItemStack item, CallbackInfoReturnable<Integer> cir) {
        DiagJournal.annihilationStoreReturn(item, cir.getReturnValueI());
    }
}
