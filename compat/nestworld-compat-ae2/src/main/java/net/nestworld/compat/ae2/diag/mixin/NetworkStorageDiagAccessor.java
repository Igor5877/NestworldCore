package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.storage.MEStorage;
import appeng.me.storage.NetworkStorage;
import java.util.List;
import java.util.NavigableMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** AE2-NETDIAG-001: what is actually mounted in the network storage, and its pending mount queue. */
@Mixin(value = NetworkStorage.class, remap = false)
public interface NetworkStorageDiagAccessor {
    @Accessor("priorityInventory")
    NavigableMap<Integer, List<MEStorage>> nw$diagPriorityInventory();

    @Accessor("mountsInUse")
    boolean nw$diagMountsInUse();

    @Accessor("queuedOperations")
    List<Object> nw$diagQueuedOperations();
}
