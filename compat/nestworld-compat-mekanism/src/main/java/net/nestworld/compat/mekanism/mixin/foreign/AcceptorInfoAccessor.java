package net.nestworld.compat.mekanism.mixin.foreign;

import net.minecraftforge.common.util.LazyOptional;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.gen.Accessor;

/** MEK-REFRESH-FAST-001: the cached source LazyOptional of one side. */
@Mixin(targets = "mekanism.common.lib.transmitter.acceptor.AcceptorCache$AcceptorInfo", remap = false)
public interface AcceptorInfoAccessor {
    @Accessor("sourceAcceptor") LazyOptional<?> nestworld$source();
}
