package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.WriteDetector;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 WRITE-DETECTOR (flag writeDetector, rig only): mutators of appeng.helpers.externalstorage.GenericStackInv. Low priority = applied first = innermost
 *  wrapper, so guard locks taken by the ChestGuard wrappers are already held when the write is classified. */
@Mixin(targets = "appeng.helpers.externalstorage.GenericStackInv", priority = 100, remap = false)
public abstract class WriteDetectorGenericStackInvMixin {

    @WrapMethod(method = "setStack(ILappeng/api/stacks/GenericStack;)V")
    private void nw$wd0(int a0, appeng.api.stacks.GenericStack a1, Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "insert(ILappeng/api/stacks/AEKey;JLappeng/api/config/Actionable;)J")
    private long nw$wd1(int a0, appeng.api.stacks.AEKey a1, long a2, appeng.api.config.Actionable a3, Operation<Long> op) {
        Object t = (a3 == appeng.api.config.Actionable.MODULATE) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1, a2, a3); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "extract(ILappeng/api/stacks/AEKey;JLappeng/api/config/Actionable;)J")
    private long nw$wd2(int a0, appeng.api.stacks.AEKey a1, long a2, appeng.api.config.Actionable a3, Operation<Long> op) {
        Object t = (a3 == appeng.api.config.Actionable.MODULATE) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1, a2, a3); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "insert(Lappeng/api/stacks/AEKey;JLappeng/api/config/Actionable;Lappeng/api/networking/security/IActionSource;)J")
    private long nw$wd3(appeng.api.stacks.AEKey a0, long a1, appeng.api.config.Actionable a2, appeng.api.networking.security.IActionSource a3, Operation<Long> op) {
        Object t = (a2 == appeng.api.config.Actionable.MODULATE) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1, a2, a3); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "extract(Lappeng/api/stacks/AEKey;JLappeng/api/config/Actionable;Lappeng/api/networking/security/IActionSource;)J")
    private long nw$wd4(appeng.api.stacks.AEKey a0, long a1, appeng.api.config.Actionable a2, appeng.api.networking.security.IActionSource a3, Operation<Long> op) {
        Object t = (a2 == appeng.api.config.Actionable.MODULATE) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1, a2, a3); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "clear()V")
    private void nw$wd5(Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { op.call(); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "readFromTag(Lnet/minecraft/nbt/ListTag;)V")
    private void nw$wd6(net.minecraft.nbt.ListTag a0, Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { op.call(a0); } finally { WriteDetector.end(t); }
    }
}
