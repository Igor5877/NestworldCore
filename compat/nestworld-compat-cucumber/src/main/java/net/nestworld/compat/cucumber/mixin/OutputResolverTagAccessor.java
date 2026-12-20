package net.nestworld.compat.cucumber.mixin;

import com.blakebr0.cucumber.crafting.OutputResolver;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read access to the tag and count of a tag output (Cucumber's own private fields, not remapped). */
@Mixin(value = OutputResolver.Tag.class, remap = false)
public interface OutputResolverTagAccessor {
    @Accessor("tag") String nw$tag();
    @Accessor("count") int nw$count();
}
