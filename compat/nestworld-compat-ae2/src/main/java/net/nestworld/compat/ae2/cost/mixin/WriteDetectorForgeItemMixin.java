package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.WriteDetector;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 WRITE-DETECTOR (flag writeDetector, rig only): mutators of net.minecraftforge.items.ItemStackHandler. Low priority = applied first = innermost
 *  wrapper, so guard locks taken by the ChestGuard wrappers are already held when the write is classified. */
@Mixin(targets = "net.minecraftforge.items.ItemStackHandler", priority = 100, remap = false)
public abstract class WriteDetectorForgeItemMixin {

    @WrapMethod(method = "setStackInSlot(ILnet/minecraft/world/item/ItemStack;)V")
    private void nw$wd0(int a0, net.minecraft.world.item.ItemStack a1, Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "insertItem(ILnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nw$wd1(int a0, net.minecraft.world.item.ItemStack a1, boolean a2, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (!a2) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1, a2); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "extractItem(IIZ)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nw$wd2(int a0, int a1, boolean a2, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (!a2) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1, a2); } finally { WriteDetector.end(t); }
    }
}
