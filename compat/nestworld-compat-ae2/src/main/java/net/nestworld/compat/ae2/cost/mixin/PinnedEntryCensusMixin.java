package net.nestworld.compat.ae2.cost.mixin;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.me.storage.NetworkStorage;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.PinnedEntryCensus;
import org.spongepowered.asm.mixin.Mixin;

/** PINNED-REGION-WRITE census (flag pinnedEntryCensus, rig only). */
@Mixin(value = NetworkStorage.class, remap = false, priority = 100)
public abstract class PinnedEntryCensusMixin {
    @WrapMethod(method = "insert")
    private long nw$pinsIns(AEKey what, long amount, Actionable type, IActionSource src, Operation<Long> op) {
        Object t = PinnedEntryCensus.enter(this);
        try { return op.call(what, amount, type, src); } finally { PinnedEntryCensus.exit(t); }
    }

    @WrapMethod(method = "extract")
    private long nw$pinsExt(AEKey what, long amount, Actionable mode, IActionSource src, Operation<Long> op) {
        Object t = PinnedEntryCensus.enter(this);
        try { return op.call(what, amount, mode, src); } finally { PinnedEntryCensus.exit(t); }
    }
}
