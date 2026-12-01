package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.networking.IGridNodeListener;
import appeng.blockentity.storage.ChestBlockEntity;
import net.nestworld.compat.ae2.glue.DiagJournal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** AE2-NETDIAG-001: observation only (GRID_NODE_STATE; cell handler -> chest map). No control-flow change. */
@Mixin(value = ChestBlockEntity.class, remap = false)
public abstract class ChestDiagMixin {
    @Shadow private boolean wasOnline;
    @Unique private boolean nw$diagBefore;

    @Inject(method = "onMainNodeStateChanged", at = @At("HEAD"))
    private void nw$diagStateHead(IGridNodeListener.State reason, CallbackInfo ci) {
        nw$diagBefore = wasOnline;
    }

    @Inject(method = "onMainNodeStateChanged", at = @At("RETURN"))
    private void nw$diagStateReturn(IGridNodeListener.State reason, CallbackInfo ci) {
        ChestBlockEntity self = (ChestBlockEntity) (Object) this;
        DiagJournal.hostState(self, nw$diagBefore, wasOnline, reason, self.getMainNode().getNode());
    }

    @Inject(method = "updateHandler", at = @At("RETURN"))
    private void nw$diagHandler(CallbackInfo ci) {
        ChestBlockEntity self = (ChestBlockEntity) (Object) this;
        DiagJournal.host(self.getCellInventory(0), "chest", self, -1);
    }
}
