package net.nestworld.compat.cucumber.mixin;

import com.blakebr0.cucumber.crafting.OutputResolver;
import com.blakebr0.cucumber.crafting.recipe.ShapelessTagRecipe;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.item.ItemStack;
import net.nestworld.compat.cucumber.Coordinator;
import net.nestworld.compat.cucumber.gate.GateState;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/**
 * Binds a tag-output recipe to the generation it was created in, fills its {@code output} cache with that generation's
 * result, and never caches a PENDING (tags not loaded yet) answer. m_8043_ = getResultItem, m_5598_ = isSpecial (SRG names
 * as compiled into Cucumber 7.0.16; checked against the reobf jar).
 */
@Mixin(value = ShapelessTagRecipe.class, remap = false)
public abstract class ShapelessTagRecipeMixin implements Coordinator.TagRecipeAccess {
    @Shadow @Final private OutputResolver outputResolver;
    @Shadow private ItemStack output;
    @Unique private int nw$gen;

    @Inject(method = "<init>(Lnet/minecraft/resources/ResourceLocation;Ljava/lang/String;Lnet/minecraft/world/item/crafting/CraftingBookCategory;Lnet/minecraft/core/NonNullList;Ljava/lang/String;I)V", at = @At("RETURN"))
    private void nw$bindGeneration(CallbackInfo ci) {
        nw$gen = Coordinator.genForNewRecipe();
    }

    @Inject(method = "m_8043_(Lnet/minecraft/core/RegistryAccess;)Lnet/minecraft/world/item/ItemStack;", at = @At("HEAD"), cancellable = true)
    private void nw$getResultItem(RegistryAccess access, CallbackInfoReturnable<ItemStack> cir) {
        if (output == null && !nw$fill()) cir.setReturnValue(ItemStack.EMPTY);
    }

    @Inject(method = "m_5598_()Z", at = @At("HEAD"), cancellable = true)
    private void nw$isSpecial(CallbackInfoReturnable<Boolean> cir) {
        if (output == null && !nw$fill()) cir.setReturnValue(true);
    }

    /** @return false while PENDING (nothing cached). */
    @Unique
    private boolean nw$fill() {
        GateState.firstCall("ShapelessTagRecipe.output");
        ItemStack s = Coordinator.resolveFor(nw$gen, outputResolver);
        if (s == null) return false;
        output = s;
        return true;
    }

    @Override public int nw$gen() { return nw$gen; }
    @Override public OutputResolver nw$resolver() { return outputResolver; }
    @Override public ItemStack nw$cachedOutput() { return output; }
    @Override public void nw$resetOutput() { output = null; }
}
