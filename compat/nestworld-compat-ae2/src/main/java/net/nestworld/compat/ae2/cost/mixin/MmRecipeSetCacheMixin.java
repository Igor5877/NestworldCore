package net.nestworld.compat.ae2.cost.mixin;

import appeng.api.crafting.IPatternDetails;
import appeng.util.inv.AppEngInternalInventory;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.util.Collection;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;
import net.nestworld.compat.ae2.glue.MmRecipeSetCache;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** MM-RECIPE-SET-CACHE call site (see {@link MmRecipeSetCache}); flag mmRecipeSetCache, default off. */
@Pseudo
@Mixin(targets = "com.atir.molecularmanipulator.blockentity.MolecularAutoCrafter", remap = false)
public abstract class MmRecipeSetCacheMixin {
    @Shadow @Final private AppEngInternalInventory patternInventory;
    @Shadow private Level decodedLevel;

    @WrapOperation(method = "decode", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/item/crafting/RecipeManager;m_44051_()Ljava/util/Collection;", remap = false))
    private Collection<Recipe<?>> nw$stableRecipeSet(RecipeManager manager, Operation<Collection<Recipe<?>>> original) {
        return MmRecipeSetCache.GLOBAL.get(manager, () -> original.call(manager));
    }

    @ModifyReturnValue(method = "decode", at = @At("RETURN"))
    private IPatternDetails nw$verifyDecode(IPatternDetails returned, int slot) {
        if (returned == null) return null;
        return MmRecipeSetCache.verifyDecode(returned, patternInventory.getStackInSlot(slot), decodedLevel);
    }
}
