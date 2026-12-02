package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.WriteDetector;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 WRITE-DETECTOR (flag writeDetector, rig only): mutators of net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity. Low priority = applied first = innermost
 *  wrapper, so guard locks taken by the ChestGuard wrappers are already held when the write is classified. */
@Mixin(value = net.minecraft.world.level.block.entity.RandomizableContainerBlockEntity.class, priority = 100)
public abstract class WriteDetectorVanillaContainerMixin {

    @WrapMethod(method = "setItem")
    private void nw$wd0(int a0, net.minecraft.world.item.ItemStack a1, Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "removeItem")
    private net.minecraft.world.item.ItemStack nw$wd1(int a0, int a1, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "removeItemNoUpdate")
    private net.minecraft.world.item.ItemStack nw$wd2(int a0, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { return op.call(a0); } finally { WriteDetector.end(t); }
    }
}
