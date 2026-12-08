package net.nestworld.compat.ae2.fixes.mixin;

import appeng.hooks.IBlockTool;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.context.UseOnContext;
import net.nestworld.compat.ae2.glue.UpstreamFixes;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * AE2-IBLOCKTOOL-USEON-001 (upstream bug in AE2 15.4.12, CONFIRMED by bytecode): {@code appeng.hooks.IBlockTool}
 * declares its abstract method under the un-reobfuscated name {@code useOn(UseOnContext)} (15.4.11: {@code m_6225_}),
 * while its only implementers ({@code EntropyManipulatorItem}, {@code ColorApplicatorItem}) implement the reobfuscated
 * {@code Item.m_6225_}. {@code BlockToolDispenseItemBehavior.execute} calls {@code IBlockTool.useOn} → a dispenser that
 * fires one of these tools throws {@code AbstractMethodError} inside a block tick.
 *
 * <p>Fix (behaviour of 15.4.11): when the tool is an {@link Item}, call {@code Item.useOn} (reobf {@code m_6225_}), which
 * is exactly the method 15.4.11's {@code IBlockTool.m_6225_} call dispatched to. Anything else: the original call.
 * Applied only when {@link UpstreamFixes#blockToolUseOnBroken()} (AE2 15.4.12 and the interface method really is the
 * unmapped {@code useOn}); on 15.4.10 / 15.4.11 the injection point does not exist and the mixin is not applied.
 */
@Mixin(targets = "appeng.hooks.BlockToolDispenseItemBehavior", remap = false)
public abstract class BlockToolDispenseUseOnMixin {
    @WrapOperation(method = "m_7498_", remap = false, at = @At(value = "INVOKE", remap = false,
            target = "Lappeng/hooks/IBlockTool;useOn(Lnet/minecraft/world/item/context/UseOnContext;)Lnet/minecraft/world/InteractionResult;"))
    private InteractionResult nw$useOnBridge(IBlockTool tool, UseOnContext ctx, Operation<InteractionResult> original) {
        if (tool instanceof Item item) {
            UpstreamFixes.blockToolBridged.increment();
            return item.useOn(ctx);
        }
        return original.call(tool, ctx);
    }
}
