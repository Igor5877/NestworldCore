package net.nestworld.compat.ae2.mixin;

import appeng.api.networking.IGridNode;
import appeng.api.storage.IStorageProvider;
import appeng.me.Grid;
import appeng.me.service.StorageService;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.NwGridBound;
import net.nestworld.compat.ae2.glue.Staging;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

/** Storage provider rebuild requests: phase-deferred, coalesced per (provider, kind) — owner-approved. */
@Mixin(value = StorageService.class, remap = false)
public abstract class StorageServiceMixin implements NwGridBound {
    @Unique private volatile Grid nw$grid;

    @Override
    public Grid nw$boundGrid() {
        return nw$grid;
    }

    @Override
    public void nw$bindGrid(Grid grid) {
        nw$grid = grid;
    }

    @WrapMethod(method = "refreshNodeStorageProvider")
    private void nw$refreshNode(IGridNode node, Operation<Void> op) {
        StorageService self = (StorageService) (Object) this;
        Grid g = nw$grid;
        Staging.apply(g, node, () -> {
                    // AE2-NETDIAG-001: observation only (mounts before/after for storage hosts when the journal is active)
                    int before = net.nestworld.compat.ae2.glue.NetDiag.mountCount(self, node);
                    op.call(node);
                    if (before >= 0) net.nestworld.compat.ae2.glue.DiagJournal.storageRefresh(node, before,
                            net.nestworld.compat.ae2.glue.NetDiag.mountCount(self, node), g);
                },
                () -> Staging.stageRebuild(g, node, "storage-node", () -> {
                    if (node.getGrid() == g) self.refreshNodeStorageProvider(node);
                    else Staging.dropStale(g, node);                // node left this grid before the drain
                }));
    }

    @WrapMethod(method = "refreshGlobalStorageProvider")
    private void nw$refreshGlobal(IStorageProvider provider, Operation<Void> op) {
        StorageService self = (StorageService) (Object) this;
        Grid g = nw$grid;
        Staging.apply(g, provider, () -> op.call(provider),
                () -> Staging.stageRebuild(g, provider, "storage-global", () -> self.refreshGlobalStorageProvider(provider)));
    }
}
