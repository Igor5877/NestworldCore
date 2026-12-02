package net.nestworld.compat.ae2.cost.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.IfaceLedger;
import org.spongepowered.asm.mixin.Mixin;

/** AE2-UNPIN-001 IFACE-LEDGER (flag ifaceLedger): PatternProviderReturnInventory.injectIntoNetwork writes its stack array
 *  directly (stock AE2, no setStack): the measured change is that operation's claim. */
@Mixin(targets = "appeng.helpers.patternprovider.PatternProviderReturnInventory", remap = false)
public abstract class IfaceLedgerReturnInvMixin {
    @WrapMethod(method = "injectIntoNetwork")
    private boolean nw$inject(appeng.api.storage.MEStorage storage, appeng.api.networking.security.IActionSource src,
            java.util.function.Consumer<appeng.api.stacks.GenericStack> cb, Operation<Boolean> op) {
        IfaceLedger.Acc acc = (IfaceLedger.Acc) this;
        long before = acc.nw$stored(), obs0 = acc.nw$observed().get();
        boolean r = op.call(storage, src, cb);
        // re-entrant writes of this inventory during the call measured themselves (both counters): subtract them
        long d = acc.nw$stored() - before - (acc.nw$observed().get() - obs0);
        acc.nw$observed().addAndGet(d);
        acc.nw$claimed().addAndGet(d);
        IfaceLedger.moved(d);
        return r;
    }
}
