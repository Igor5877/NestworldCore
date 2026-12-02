package net.nestworld.compat.mekanism.mixin.foreign;

import java.util.Map;
import mekanism.common.lib.transmitter.acceptor.AbstractAcceptorCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** MEK-REFRESH-FAST-001: read access to the per-side acceptor cache. */
@SuppressWarnings("rawtypes")
@Mixin(value = AbstractAcceptorCache.class, remap = false)
public interface AcceptorCacheAccessor {
    @Accessor("cachedAcceptors") Map nestworld$cachedAcceptors();
}
