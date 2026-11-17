package net.nestworld.compat.ae2.cost.mixin;

import appeng.me.cells.BasicCellInventory;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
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

/** LIST-MEMO (flag listMemo, default off): BasicCellInventory lists storedAmounts; in AE2 15.4.10/11 that map is written
 *  only by put (innerInsert, extract, loadCellItems) and remove (extract), and replaced only in getCellItems (identity is
 *  part of the memo signature). The version is bumped after every write. */
@Mixin(value = BasicCellInventory.class, remap = false)
public abstract class BasicCellInventoryListMemoMixin implements ListVersioned {
    @Unique private final AtomicLong nw$lv = new AtomicLong();

    @Shadow private Object2LongMap<?> storedAmounts;

    @Override public boolean nw$lmListable() { return storedAmounts != null; }
    @Override public Object nw$lmIdentity() { return storedAmounts; }

    @Override public long nw$listVersion() { return nw$lv.get(); }

    @Unique private void nw$bump() { if (!ListMemo.NEG_CELL) nw$lv.incrementAndGet(); }

    @Inject(method = "innerInsert", require = 1, at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lit/unimi/dsi/fastutil/objects/Object2LongMap;put(Ljava/lang/Object;J)J"))
    private void nw$lmInsert(CallbackInfoReturnable<Long> cir) { nw$bump(); }

    @Inject(method = "extract", require = 2, at = {
            @At(value = "INVOKE", shift = At.Shift.AFTER, target = "Lit/unimi/dsi/fastutil/objects/Object2LongMap;put(Ljava/lang/Object;J)J"),
            @At(value = "INVOKE", shift = At.Shift.AFTER, target = "Lit/unimi/dsi/fastutil/objects/Object2LongMap;remove(Ljava/lang/Object;J)Z")})
    private void nw$lmExtract(CallbackInfoReturnable<Long> cir) { nw$bump(); }

    @Inject(method = "loadCellItems", require = 1, at = @At(value = "INVOKE", shift = At.Shift.AFTER,
            target = "Lit/unimi/dsi/fastutil/objects/Object2LongMap;put(Ljava/lang/Object;J)J"))
    private void nw$lmLoad(CallbackInfo ci) { nw$bump(); }
}
