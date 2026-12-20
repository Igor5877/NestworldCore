package net.nestworld.compat.cucumber.mixin;

import com.blakebr0.cucumber.crafting.OutputResolver;
import com.blakebr0.cucumber.crafting.recipe.ShapelessTagRecipe;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.world.item.ItemStack;
import net.nestworld.compat.cucumber.Coordinator;
import net.nestworld.compat.cucumber.gate.GateState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * toNetwork re-resolves the output instead of using the recipe's cache. Redirect that one call to the recipe's own
 * generation, so the packet carries exactly what the server crafts. The packet layout is unchanged (same writeItemStack).
 */
@Mixin(value = ShapelessTagRecipe.Serializer.class, remap = false)
public abstract class ShapelessTagSerializerMixin {
    @Redirect(method = "toNetwork(Lnet/minecraft/network/FriendlyByteBuf;Lcom/blakebr0/cucumber/crafting/recipe/ShapelessTagRecipe;)V",
            at = @At(value = "INVOKE", target = "Lcom/blakebr0/cucumber/crafting/OutputResolver;resolve()Lnet/minecraft/world/item/ItemStack;"))
    private ItemStack nw$resolveForPacket(OutputResolver resolver, FriendlyByteBuf buffer, ShapelessTagRecipe recipe) {
        GateState.firstCall("ShapelessTagSerializer.toNetwork");
        ItemStack s = Coordinator.resolveFor(((Coordinator.TagRecipeAccess) recipe).nw$gen(), resolver);
        return s == null ? ItemStack.EMPTY : s;
    }
}
