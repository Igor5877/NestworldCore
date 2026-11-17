package net.nestworld.compat.ae2.appliedenh.mixin;

import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;
import appeng.me.storage.NetworkStorage;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.IdentityHashMap;
import net.nestworld.compat.ae2.glue.ListMemo;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * LIST-MEMO (flag listMemo, default off). OUTER wrapper (config priority 1500 &gt; 1000) of the per-mount
 * {@code MEStorage.getAvailableStacks} call in NetworkStorage.getAvailableStacks, which appliedenhancements 1.1.2 also wraps
 * (collectAvailableStacks: fresh local counter, infinite refresh, merge into the output). See {@link ListMemo}.
 */
@Mixin(value = NetworkStorage.class, remap = false)
public abstract class NetworkStorageListMemoMixin {
    @Unique private IdentityHashMap<MEStorage, Object> nw$listMemo;

    @WrapOperation(method = "getAvailableStacks", require = 0, at = @At(value = "INVOKE",
            target = "Lappeng/api/storage/MEStorage;getAvailableStacks(Lappeng/api/stacks/KeyCounter;)V"))
    private void nestworld$listMemo(MEStorage storage, KeyCounter output, Operation<Void> original) {
        IdentityHashMap<MEStorage, Object> m = nw$listMemo;
        if (m == null && ListMemo.mayUse()) nw$listMemo = m = new IdentityHashMap<>();
        ListMemo.visit((NetworkStorage) (Object) this, m, storage, output, original);
    }

    @Inject(method = "unmount", require = 0, at = @At("RETURN"))
    private void nestworld$listMemoForget(MEStorage storage, CallbackInfo ci) {
        IdentityHashMap<MEStorage, Object> m = nw$listMemo;
        if (m != null && ListMemo.mayUse()) m.remove(storage);
    }
}
