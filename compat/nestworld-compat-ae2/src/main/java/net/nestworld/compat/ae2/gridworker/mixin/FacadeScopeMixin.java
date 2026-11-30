package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.me.storage.ExternalStorageFacade;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.ChestGuard;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 guardLocalLocks: a storage-bus facade insert/extract holds the target's local lock for the whole operation. */
@Mixin(value = ExternalStorageFacade.class, remap = false)
public abstract class FacadeScopeMixin {
    @WrapMethod(method = "insert")
    private long nw$scopeInsert(AEKey what, long amount, Actionable mode, IActionSource source, Operation<Long> op) {
        ChestGuard.beginScope();
        try { return op.call(what, amount, mode, source); } finally { ChestGuard.endScope(); }
    }

    @WrapMethod(method = "extract")
    private long nw$scopeExtract(AEKey what, long amount, Actionable mode, IActionSource source, Operation<Long> op) {
        ChestGuard.beginScope();
        try { return op.call(what, amount, mode, source); } finally { ChestGuard.endScope(); }
    }
}
