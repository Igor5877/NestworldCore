package net.nestworld.compat.ae2.craftpath.mixin;

import appeng.api.stacks.GenericStack;
import java.util.List;
import net.nestworld.compat.ae2.glue.BusyVersioned;
import net.nestworld.compat.ae2.glue.VersionedSendList;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 0.10.11 BUSY-SKIP (flag craftBusySkip): AdvancedAE's pattern provider send list carries a version (see VersionedSendList). */
@Pseudo
@Mixin(targets = "net.pedroksl.advanced_ae.common.logic.AdvPatternProviderLogic", remap = false)
public abstract class BusyVersionAdvProviderMixin implements BusyVersioned {
    @Shadow @Final @Mutable private List<GenericStack> sendList;

    @Inject(method = "<init>*", at = @At("RETURN"))
    private void nw$versionedSendList(CallbackInfo ci) {
        if (!(sendList instanceof VersionedSendList)) sendList = new VersionedSendList<>(sendList);
    }

    @Override
    public long nw$busyVersion() {
        return sendList instanceof VersionedSendList<?> v ? v.version() : -1L;
    }
}
