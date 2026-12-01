package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.networking.IGridNode;
import appeng.me.service.StorageService;
import appeng.me.storage.NetworkStorage;
import java.util.List;
import java.util.Map;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** AE2-NETDIAG-001: read-only view of the storage service's provider states (P(G) holders only). */
@Mixin(value = StorageService.class, remap = false)
public interface StorageServiceDiagAccessor {
    @Accessor("nodeProviders")
    Map<IGridNode, Object> nw$diagNodeProviders();

    @Accessor("globalProviders")
    List<Object> nw$diagGlobalProviders();

    @Accessor("storage")
    NetworkStorage nw$diagStorage();
}
