package net.nestworld.compat.ae2.gridworker.mixin;

import java.util.concurrent.locks.ReentrantLock;
import net.nestworld.compat.ae2.glue.ChestGuard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** AE2-UNPIN-001 GUARD-LOCK-FIELD (flag guardLockField): the interface inventory's local lock, cached on the object. */
@Mixin(value = appeng.helpers.externalstorage.GenericStackInv.class, remap = false)
public abstract class GenericStackInvLockFieldMixin implements ChestGuard.LocalLockHolder {
    @Unique private volatile ReentrantLock nw$lock;

    @Override public ReentrantLock nw$localLock() { return nw$lock; }

    @Override public void nw$localLock(ReentrantLock l) { nw$lock = l; }
}
