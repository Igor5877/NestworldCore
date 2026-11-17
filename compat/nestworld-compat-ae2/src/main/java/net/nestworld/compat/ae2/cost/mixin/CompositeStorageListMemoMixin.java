package net.nestworld.compat.ae2.cost.mixin;

import appeng.me.storage.CompositeStorage;
import java.util.concurrent.atomic.AtomicLong;
import net.nestworld.compat.ae2.glue.ListMemo;
import net.nestworld.compat.ae2.glue.ListVersioned;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** LIST-MEMO (flag listMemo, default off): CompositeStorage's listed contents (InventoryCache front buffer) change only in
 *  InventoryCache.update(), whose only two callers are onTick and getAvailableStacks; the version is bumped after each. */
@Mixin(value = CompositeStorage.class, remap = false)
public abstract class CompositeStorageListMemoMixin implements ListVersioned {
    @Unique private final AtomicLong nw$lv = new AtomicLong();

    @Shadow private boolean forceCacheRebuild;

    @Override public boolean nw$lmListable() { return !forceCacheRebuild; }
    @Override public Object nw$lmIdentity() { return null; }

    @Override public long nw$listVersion() { return nw$lv.get(); }

    @Inject(method = "onTick", require = 1, at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lappeng/me/storage/CompositeStorage$InventoryCache;update()Z"))
    private void nw$lmTick(CallbackInfoReturnable<?> cir) { if (!ListMemo.NEG_COMPOSITE) nw$lv.incrementAndGet(); }

    @Inject(method = "getAvailableStacks", require = 1, at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lappeng/me/storage/CompositeStorage$InventoryCache;update()Z"))
    private void nw$lmList(CallbackInfo ci) { if (!ListMemo.NEG_COMPOSITE) nw$lv.incrementAndGet(); }
}
