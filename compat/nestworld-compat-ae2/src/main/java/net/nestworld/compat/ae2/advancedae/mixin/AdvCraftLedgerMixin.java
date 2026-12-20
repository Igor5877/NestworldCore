package net.nestworld.compat.ae2.advancedae.mixin;

import appeng.api.config.Actionable;
import appeng.api.stacks.AEKey;
import appeng.crafting.inv.ListCraftingInventory;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.nestworld.compat.ae2.glue.CraftLedger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

/**
 * 0.10.10 CRAFT-LEDGER for the AdvancedAE CPU (rig flag ifaceLedger / advCpuCensus): the same unit conservation as
 * {@code CraftLedgerMixin} (AE2 CPU) — submit (initial extraction), intermediates / final outputs (insert), pushed units
 * (AdvCraftPushCensusMixin), storeItems (stored back), finishJob (empty at end), NBT load — booked as CPU kind "adv",
 * plus a per-key signed balance (swap of two keys with an unchanged total is visible: {@link CraftLedger#keyBalance}).
 */
@Pseudo
@Mixin(targets = "net.pedroksl.advanced_ae.common.logic.AdvCraftingCPULogic", remap = false)
public abstract class AdvCraftLedgerMixin implements CraftLedger.Inv {
    @Shadow @Final private ListCraftingInventory inventory;

    @Unique
    public long nw$invSum() {
        long s = 0;
        for (var e : inventory.list) s += e.getLongValue();
        return s;
    }

    @Unique
    public void nw$invKeys(java.util.Map<AEKey, Long> out) {
        for (var e : inventory.list) out.merge(e.getKey(), e.getLongValue(), Long::sum);
    }

    @WrapMethod(method = "trySubmitJob")
    private appeng.api.networking.crafting.ICraftingSubmitResult nw$submit(appeng.api.networking.IGrid g, appeng.api.networking.crafting.ICraftingPlan plan,
            appeng.api.networking.security.IActionSource src, appeng.api.networking.crafting.ICraftingRequester req,
            Operation<appeng.api.networking.crafting.ICraftingSubmitResult> op) {
        CraftLedger.seen(this, "adv");
        var before = CraftLedger.keys(this);
        long b = nw$invSum();
        var r = op.call(g, plan, src, req);
        long d = nw$invSum() - b;
        if (r.successful()) { CraftLedger.submit(d, "adv"); CraftLedger.keyDelta(before, this, +1); } else CraftLedger.other(d);
        return r;
    }

    @WrapMethod(method = "executeCrafting")
    private int nw$exec(int max, appeng.me.service.CraftingService cs, appeng.api.networking.energy.IEnergyService es,
            net.minecraft.world.level.Level level, Operation<Integer> op) {
        CraftLedger.seen(this, "adv");
        long b = nw$invSum(), m = CraftLedger.pushMark();
        int r = op.call(max, cs, es, level);
        CraftLedger.exec(nw$invSum() - b, CraftLedger.pushSince(m));
        return r;
    }

    @WrapMethod(method = "insert")
    private long nw$insert(AEKey what, long amount, Actionable type, Operation<Long> op) {
        if (type != Actionable.MODULATE) return op.call(what, amount, type);
        long b = nw$invSum(), m = CraftLedger.storedMark();
        var before = CraftLedger.keys(this);
        long km = CraftLedger.keyStoredMark();
        try {
            long r = op.call(what, amount, type);
            long d = nw$invSum() - b;
            CraftLedger.intermediate(d + CraftLedger.storedMark() - m, "adv");
            CraftLedger.keyDelta(before, this, +1);
            return r;
        } finally {
            CraftLedger.keyUnstoreSince(km);   // a final output finishing the job: its storeItems part is booked there
        }
    }

    @WrapMethod(method = "storeItems")
    private void nw$store(Operation<Void> op) {
        var before = CraftLedger.keys(this);
        long b = nw$invSum();
        op.call();
        CraftLedger.stored(b - nw$invSum(), "adv");
        CraftLedger.keyStored(before, this);
    }

    @WrapMethod(method = "finishJob")
    private void nw$finish(boolean success, Operation<Void> op) {
        op.call(success);
        CraftLedger.finished(nw$invSum());
    }

    @WrapMethod(method = "readFromNBT")
    private void nw$read(net.minecraft.nbt.CompoundTag tag, Operation<Void> op) {
        CraftLedger.seen(this, "adv");
        var before = CraftLedger.keys(this);
        long b = nw$invSum();
        op.call(tag);
        CraftLedger.load(nw$invSum() - b);
        CraftLedger.keyDelta(before, this, +1);
    }
}
