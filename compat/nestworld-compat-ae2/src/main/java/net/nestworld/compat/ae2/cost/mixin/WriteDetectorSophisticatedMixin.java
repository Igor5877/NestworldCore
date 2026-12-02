package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.WriteDetector;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 WRITE-DETECTOR (flag writeDetector, rig only): mutators of net.p3pp3rf1y.sophisticatedcore.inventory.InventoryHandler. Low priority = applied first = innermost
 *  wrapper, so guard locks taken by the ChestGuard wrappers are already held when the write is classified. */
@Mixin(targets = "net.p3pp3rf1y.sophisticatedcore.inventory.InventoryHandler", priority = 100, remap = false)
public abstract class WriteDetectorSophisticatedMixin {
    @org.spongepowered.asm.mixin.Shadow @org.spongepowered.asm.mixin.Final protected net.p3pp3rf1y.sophisticatedcore.api.IStorageWrapper storageWrapper;

    @WrapMethod(method = "insertItem(ILnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nw$wd0(int a0, net.minecraft.world.item.ItemStack a1, boolean a2, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (!a2) ? WriteDetector.begin(storageWrapper) : null;
        try { return op.call(a0, a1, a2); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "insertItem(Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nw$wd1(net.minecraft.world.item.ItemStack a0, boolean a1, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (!a1) ? WriteDetector.begin(storageWrapper) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "insertItemOnlyToSlot(ILnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nw$wd2(int a0, net.minecraft.world.item.ItemStack a1, boolean a2, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (!a2) ? WriteDetector.begin(storageWrapper) : null;
        try { return op.call(a0, a1, a2); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "extractItem(IIZ)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nw$wd3(int a0, int a1, boolean a2, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (!a2) ? WriteDetector.begin(storageWrapper) : null;
        try { return op.call(a0, a1, a2); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "extractItem(Lnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nw$wd4(net.minecraft.world.item.ItemStack a0, boolean a1, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (!a1) ? WriteDetector.begin(storageWrapper) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "extractItemInternal(IIZ)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nw$wd5(int a0, int a1, boolean a2, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (!a2) ? WriteDetector.begin(storageWrapper) : null;
        try { return op.call(a0, a1, a2); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "setStackInSlot(ILnet/minecraft/world/item/ItemStack;)V")
    private void nw$wd6(int a0, net.minecraft.world.item.ItemStack a1, Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(storageWrapper) : null;
        try { op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "setSlotStack(ILnet/minecraft/world/item/ItemStack;)V")
    private void nw$wd7(int a0, net.minecraft.world.item.ItemStack a1, Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(storageWrapper) : null;
        try { op.call(a0, a1); } finally { WriteDetector.end(t); }
    }
}
