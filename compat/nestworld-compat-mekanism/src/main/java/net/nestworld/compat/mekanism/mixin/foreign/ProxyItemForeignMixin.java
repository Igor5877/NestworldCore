package net.nestworld.compat.mekanism.mixin.foreign;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.mekanism.foreign.ForeignGuard;
import org.spongepowered.asm.mixin.Mixin;


/** MEK-FOREIGN-THREAD-001 path 2: capability access into a Mekanism tile or transmitter (any caller, any thread) under the guard. */
@SuppressWarnings({"rawtypes", "unchecked"})
@Mixin(value = mekanism.common.capabilities.proxy.ProxyItemHandler.class, remap = false)
public abstract class ProxyItemForeignMixin {
    @WrapMethod(method = "insertItem(ILnet/minecraft/world/item/ItemStack;Z)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nestworld$w18(int i, net.minecraft.world.item.ItemStack s, boolean sim, Operation<net.minecraft.world.item.ItemStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(i, s, sim); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "extractItem(IIZ)Lnet/minecraft/world/item/ItemStack;")
    private net.minecraft.world.item.ItemStack nestworld$w19(int i, int n, boolean sim, Operation<net.minecraft.world.item.ItemStack> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { return original.call(i, n, sim); } finally { ForeignGuard.exit(t); }
    }

    @WrapMethod(method = "setStackInSlot(ILnet/minecraft/world/item/ItemStack;)V")
    private void nestworld$w20(int i, net.minecraft.world.item.ItemStack s, Operation<Void> original) {
        int t = ForeignGuard.enter(ForeignGuard.P_PROXY);
        try { original.call(i, s); } finally { ForeignGuard.exit(t); }
    }

}
