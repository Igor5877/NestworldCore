package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.WriteDetector;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 WRITE-DETECTOR (flag writeDetector, rig only): mutators of mekanism.common.inventory.slot.BasicInventorySlot. Low priority = applied first = innermost
 *  wrapper, so guard locks taken by the ChestGuard wrappers are already held when the write is classified. */
@Mixin(targets = "mekanism.common.inventory.slot.BasicInventorySlot", priority = 100, remap = false)
public abstract class WriteDetectorMekSlotMixin {

    @WrapMethod(method = "setStack(Lnet/minecraft/world/item/ItemStack;)V")
    private void nw$wd0(net.minecraft.world.item.ItemStack a0, Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { op.call(a0); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "setStackUnchecked(Lnet/minecraft/world/item/ItemStack;)V")
    private void nw$wd1(net.minecraft.world.item.ItemStack a0, Operation<Void> op) {
        Object t = (true) ? WriteDetector.begin(this) : null;
        try { op.call(a0); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "insertItem(Lnet/minecraft/world/item/ItemStack;Lmekanism/api/Action;Lmekanism/api/AutomationType;)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nw$wd2(net.minecraft.world.item.ItemStack a0, mekanism.api.Action a1, mekanism.api.AutomationType a2, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1, a2); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "extractItem(ILmekanism/api/Action;Lmekanism/api/AutomationType;)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nw$wd3(int a0, mekanism.api.Action a1, mekanism.api.AutomationType a2, Operation<net.minecraft.world.item.ItemStack> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1, a2); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "setStackSize(ILmekanism/api/Action;)I")
    private int nw$wd4(int a0, mekanism.api.Action a1, Operation<Integer> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }

    @WrapMethod(method = "growStack(ILmekanism/api/Action;)I")
    private int nw$wd5(int a0, mekanism.api.Action a1, Operation<Integer> op) {
        Object t = (a1.execute()) ? WriteDetector.begin(this) : null;
        try { return op.call(a0, a1); } finally { WriteDetector.end(t); }
    }
}
