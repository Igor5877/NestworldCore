package net.nestworld.compat.ae2.diag.mixin;

import appeng.helpers.InventoryAction;
import appeng.menu.slot.CraftingTermSlot;
import net.minecraft.world.entity.player.Player;
import net.nestworld.compat.ae2.glue.DiagJournal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** AE2-NETDIAG-001 (0.9.10): ingredients pulled from the network by a crafting terminal result click ("craft_result"). */
@Mixin(value = CraftingTermSlot.class, remap = false)
public abstract class CraftingTermSlotDiagMixin {
    @Inject(method = "doClick", at = @At("HEAD"))
    private void nw$diagCraftHead(InventoryAction action, Player who, CallbackInfo ci) {
        DiagJournal.causePush("craft_result");
    }

    @Inject(method = "doClick", at = @At("RETURN"))
    private void nw$diagCraftReturn(InventoryAction action, Player who, CallbackInfo ci) {
        DiagJournal.causePop();
    }
}
