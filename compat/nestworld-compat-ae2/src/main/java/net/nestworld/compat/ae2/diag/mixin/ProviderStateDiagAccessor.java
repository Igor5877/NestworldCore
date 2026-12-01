package net.nestworld.compat.ae2.diag.mixin;

import appeng.api.storage.IStorageProvider;
import appeng.api.storage.MEStorage;
import java.util.Set;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** AE2-NETDIAG-001: what one provider believes it has mounted. */
@Mixin(targets = "appeng.me.service.StorageService$ProviderState", remap = false)
public interface ProviderStateDiagAccessor {
    @Accessor("provider")
    IStorageProvider nw$diagProvider();

    @Accessor("inventories")
    Set<MEStorage> nw$diagInventories();

    @Accessor("mounted")
    boolean nw$diagMounted();
}
