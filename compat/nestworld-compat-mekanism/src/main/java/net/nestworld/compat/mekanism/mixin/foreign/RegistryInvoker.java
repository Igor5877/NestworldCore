package net.nestworld.compat.mekanism.mixin.foreign;

import java.util.Set;
import mekanism.common.lib.transmitter.TransmitterNetworkRegistry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.gen.Invoker;

/** MEK-FOREIGN-THREAD-001 fine mode: the registry tick split into its WRITE (housekeeping) and READ (network loop) parts. */
@SuppressWarnings("rawtypes")
@Mixin(value = TransmitterNetworkRegistry.class, remap = false)
public interface RegistryInvoker {
    @Invoker("handleChangedChunks") void nestworld$handleChangedChunks();
    @Invoker("removeInvalidTransmitters") void nestworld$removeInvalidTransmitters();
    @Invoker("assignOrphans") void nestworld$assignOrphans();
    @Invoker("commitChanges") void nestworld$commitChanges();
    @Accessor("networks") Set nestworld$networks();
    @Accessor("invalidTransmitters") Set nestworld$invalid();
    @Accessor("newOrphanTransmitters") java.util.Map nestworld$orphans();
    @Accessor("changedTicketChunks") it.unimi.dsi.fastutil.objects.Object2BooleanMap nestworld$changedTicketChunks();
    @Accessor("networksToChange") Set nestworld$networksToChange();
}
