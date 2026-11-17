package net.nestworld.compat.ae2.cost.mixin;

import appeng.api.config.IncludeExclude;
import appeng.me.storage.MEInventoryHandler;
import appeng.util.prioritylist.IPartitionList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** LIST-MEMO: the MEInventoryHandler state its getAvailableStacks depends on. */
@Mixin(value = MEInventoryHandler.class, remap = false)
public interface MEInventoryHandlerListMemoAccessor {
    @Accessor("partitionList") IPartitionList nw$lmPartitionList();
    @Accessor("partitionListMode") IncludeExclude nw$lmMode();
    @Accessor("filterAvailableContents") boolean nw$lmFilterAvailable();
    @Accessor("allowExtraction") boolean nw$lmAllowExtraction();
    @Accessor("gettingAvailableContent") boolean nw$lmReentered();
}
