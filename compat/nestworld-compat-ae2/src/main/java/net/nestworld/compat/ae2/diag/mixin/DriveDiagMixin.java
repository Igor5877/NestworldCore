package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.networking.IGridNodeListener;
import appeng.blockentity.storage.DriveBlockEntity;
import net.nestworld.compat.ae2.glue.DiagJournal;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** AE2-NETDIAG-001: observation only (GRID_NODE_STATE; cell watcher -> drive slot map). No control-flow change. */
@Mixin(value = DriveBlockEntity.class, remap = false)
public abstract class DriveDiagMixin {
    @Shadow private boolean wasOnline;
    @Unique private boolean nw$diagBefore;

    @Inject(method = "onMainNodeStateChanged", at = @At("HEAD"))
    private void nw$diagStateHead(IGridNodeListener.State reason, CallbackInfo ci) {
        nw$diagBefore = wasOnline;
    }

    @Inject(method = "onMainNodeStateChanged", at = @At("RETURN"))
    private void nw$diagStateReturn(IGridNodeListener.State reason, CallbackInfo ci) {
        DriveBlockEntity self = (DriveBlockEntity) (Object) this;
        DiagJournal.hostState(self, nw$diagBefore, wasOnline, reason, self.getMainNode().getNode());
    }

    @Inject(method = "updateStateForSlot", at = @At("RETURN"))
    private void nw$diagSlot(int slot, org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable<Double> cir) {
        DriveBlockEntity self = (DriveBlockEntity) (Object) this;
        DiagJournal.host(self.getCellInventory(slot), "drive", self, slot);
    }
}
