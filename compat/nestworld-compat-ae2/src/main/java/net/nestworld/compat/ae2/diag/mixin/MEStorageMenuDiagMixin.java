package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.stacks.AEKey;
import appeng.helpers.InventoryAction;
import appeng.menu.me.common.MEStorageMenu;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.nestworld.compat.ae2.glue.DiagJournal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** AE2-NETDIAG-001 (0.9.10): the terminal call site of an ME_INSERT / ME_EXTRACT ("cause"). Observation only. */
@Mixin(value = MEStorageMenu.class, remap = false)
public abstract class MEStorageMenuDiagMixin {
    @Inject(method = "handleNetworkInteraction", at = @At("HEAD"))
    private void nw$diagClickHead(ServerPlayer player, AEKey clickedKey, InventoryAction action, CallbackInfo ci) {
        DiagJournal.causePush(action == InventoryAction.SHIFT_CLICK ? "terminal_shift" : "terminal_click");
    }

    @Inject(method = "handleNetworkInteraction", at = @At("RETURN"))
    private void nw$diagClickReturn(ServerPlayer player, AEKey clickedKey, InventoryAction action, CallbackInfo ci) {
        DiagJournal.causePop();
    }

    @Inject(method = "transferStackToMenu", at = @At("HEAD"))
    private void nw$diagShiftHead(ItemStack input, CallbackInfoReturnable<ItemStack> cir) {
        DiagJournal.causePush("terminal_shift");
    }

    @Inject(method = "transferStackToMenu", at = @At("RETURN"))
    private void nw$diagShiftReturn(ItemStack input, CallbackInfoReturnable<ItemStack> cir) {
        DiagJournal.causePop();
    }

    @Inject(method = "putCarriedItemIntoNetwork", at = @At("HEAD"))
    private void nw$diagDropHead(boolean singleItem, CallbackInfo ci) {
        DiagJournal.causePush("terminal_drop");
    }

    @Inject(method = "putCarriedItemIntoNetwork", at = @At("RETURN"))
    private void nw$diagDropReturn(boolean singleItem, CallbackInfo ci) {
        DiagJournal.causePop();
    }
}
