package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.me.GridEventBus;
import java.util.Map;
import java.util.function.Function;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

/**
 * AE2-UNPIN-001 CONC-STATIC-001: {@code GridEventBus.EVENTS} is a static HashMap filled lazily by
 * {@code computeIfAbsent} on the first post of an event class. Two grids posting at once (worker + MAIN) could insert
 * concurrently / read during a resize and replace a subscribed entry by an empty one (handlers lost). Reads stay
 * lock-free; a miss takes one class lock and re-checks (a racy HashMap get may miss, never returns a wrong value).
 */
@Mixin(value = GridEventBus.class, remap = false)
public abstract class GridEventBusConcurrencyMixin {
    @Redirect(method = "getSubscriptions", at = @At(value = "INVOKE",
            target = "Ljava/util/Map;computeIfAbsent(Ljava/lang/Object;Ljava/util/function/Function;)Ljava/lang/Object;"), require = 1)
    private static Object nw$computeIfAbsent(Map<Object, Object> map, Object key, Function<Object, Object> factory) {
        Object v = map.get(key);
        if (v != null) return v;
        synchronized (GridEventBus.class) {
            return map.computeIfAbsent(key, factory);
        }
    }
}
