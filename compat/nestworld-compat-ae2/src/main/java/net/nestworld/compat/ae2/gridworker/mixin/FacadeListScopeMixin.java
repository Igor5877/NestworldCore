package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.api.stacks.KeyCounter;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.ChestGuard;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 guardLocalLocks: a storage-bus facade listing reads the whole target under its local lock (atomic view). */
@Mixin(targets = { "appeng.me.storage.ExternalStorageFacade$ItemHandlerFacade", "appeng.me.storage.ExternalStorageFacade$FluidHandlerFacade" },
        remap = false)
public abstract class FacadeListScopeMixin {
    @WrapMethod(method = "getAvailableStacks")
    private void nw$scopeList(KeyCounter out, Operation<Void> op) {
        ChestGuard.beginScope();
        try { op.call(out); } finally { ChestGuard.endScope(); }
    }
}
