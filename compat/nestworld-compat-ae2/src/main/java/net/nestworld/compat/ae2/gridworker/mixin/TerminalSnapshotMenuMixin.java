package net.nestworld.compat.ae2.gridworker.mixin;

import appeng.menu.me.common.MEStorageMenu;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.TerminalSnapshot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** TERMINAL-SNAPSHOT: mark the network listing of a terminal broadcast as this menu's (see {@link TerminalSnapshot}). */
@Mixin(value = MEStorageMenu.class, remap = false)
public abstract class TerminalSnapshotMenuMixin {
    @Unique private final long[] nw$lastListing = new long[1];

    @WrapMethod(method = "broadcastChanges", remap = true)
    private void nw$broadcast(Operation<Void> op) {
        if (!TerminalSnapshot.ON) { op.call(); return; }
        long[] prev = TerminalSnapshot.enterMenu(nw$lastListing);
        try {
            op.call();
        } finally {
            TerminalSnapshot.exitMenu(prev);
        }
    }
}
