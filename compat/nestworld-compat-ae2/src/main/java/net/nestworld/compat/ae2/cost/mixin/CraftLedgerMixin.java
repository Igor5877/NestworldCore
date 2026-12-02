package net.nestworld.compat.ae2.cost.mixin;

import appeng.api.config.Actionable;
import appeng.api.stacks.AEKey;
import appeng.crafting.inv.ListCraftingInventory;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.CraftLedger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/** AE2-UNPIN-001 CRAFT-LEDGER (flag ifaceLedger, rig only): see {@link CraftLedger}. */
@Mixin(targets = "appeng.crafting.execution.CraftingCpuLogic", remap = false)
public abstract class CraftLedgerMixin implements CraftLedger.Inv {
    @Shadow @Final private ListCraftingInventory inventory;

    @Unique
    public long nw$invSum() {
        long s = 0;
        for (var e : inventory.list) s += e.getLongValue();
        return s;
    }

    @WrapMethod(method = "trySubmitJob")
    private appeng.api.networking.crafting.ICraftingSubmitResult nw$submit(appeng.api.networking.IGrid g, appeng.api.networking.crafting.ICraftingPlan plan,
            appeng.api.networking.security.IActionSource src, appeng.api.networking.crafting.ICraftingRequester req,
            Operation<appeng.api.networking.crafting.ICraftingSubmitResult> op) {
        CraftLedger.seen(this);
        long b = nw$invSum();
        var r = op.call(g, plan, src, req);
        long d = nw$invSum() - b;
        if (r.successful()) CraftLedger.submit(d); else CraftLedger.other(d);   // failed submit: tryExtractInitialItems should roll back (d = 0)
        return r;
    }

    @WrapMethod(method = "executeCrafting")
    private int nw$exec(int max, appeng.me.service.CraftingService cs, appeng.api.networking.energy.IEnergyService es,
            net.minecraft.world.level.Level level, Operation<Integer> op) {
        CraftLedger.seen(this);
        long b = nw$invSum(), m = CraftLedger.pushMark();
        int r = op.call(max, cs, es, level);
        CraftLedger.exec(nw$invSum() - b, CraftLedger.pushSince(m));
        return r;
    }

    @WrapMethod(method = "insert")
    private long nw$insert(AEKey what, long amount, Actionable type, Operation<Long> op) {
        if (type != Actionable.MODULATE) return op.call(what, amount, type);
        long b = nw$invSum(), m = CraftLedger.storedMark();
        long r = op.call(what, amount, type);
        long d = nw$invSum() - b;
        // a final output finishing the job runs finishJob → storeItems inside this call: that part is attributed there
        CraftLedger.intermediate(d + CraftLedger.storedMark() - m);
        return r;
    }

    @WrapMethod(method = "storeItems")
    private void nw$store(Operation<Void> op) {
        long b = nw$invSum();
        op.call();
        long d = b - nw$invSum();
        CraftLedger.stored(d);
    }

    @WrapMethod(method = "finishJob")
    private void nw$finish(boolean success, Operation<Void> op) {
        op.call(success);
        CraftLedger.finished(nw$invSum());
    }

    @WrapMethod(method = "readFromNBT")
    private void nw$read(net.minecraft.nbt.CompoundTag tag, Operation<Void> op) {
        CraftLedger.seen(this);
        long b = nw$invSum();
        op.call(tag);
        CraftLedger.load(nw$invSum() - b);
    }
}
