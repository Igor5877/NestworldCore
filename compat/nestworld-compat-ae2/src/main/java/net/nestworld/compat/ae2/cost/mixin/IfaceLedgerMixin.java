package net.nestworld.compat.ae2.cost.mixin;

import appeng.api.config.Actionable;
import appeng.api.networking.security.IActionSource;
import appeng.api.stacks.AEKey;
import appeng.api.stacks.GenericStack;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;
import net.nestworld.compat.ae2.glue.ChestGuard;
import net.nestworld.compat.ae2.glue.IfaceLedger;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** AE2-UNPIN-001 IFACE-LEDGER (flag ifaceLedger): see {@link IfaceLedger}. */
@Mixin(value = appeng.helpers.externalstorage.GenericStackInv.class, remap = false)
public abstract class IfaceLedgerMixin implements IfaceLedger.Acc {
    @Shadow @Final protected GenericStack[] stacks;
    @Unique private final AtomicLong nw$claimed = new AtomicLong(), nw$observed = new AtomicLong();
    /** last writers of this inventory (thread name, ms, own delta) — attribution of per-call mismatches */
    @Unique private final java.util.ArrayDeque<String> nw$writers = new java.util.ArrayDeque<>(8);

    @Override public AtomicLong nw$claimed() { return nw$claimed; }
    @Override public AtomicLong nw$observed() { return nw$observed; }

    @Override public long nw$stored() {
        long s = 0;
        for (GenericStack g : stacks) if (g != null) s += g.amount();
        return s;
    }

    @Override public String nw$describe() {
        StringBuilder sb = new StringBuilder(getClass().getSimpleName()).append('[');
        for (GenericStack g : stacks) if (g != null && sb.length() < 120) sb.append(g.what()).append('x').append(g.amount()).append(' ');
        return sb.append(']').toString();
    }

    @Inject(method = "<init>(Ljava/lang/Runnable;Lappeng/helpers/externalstorage/GenericStackInv$Mode;I)V", at = @At("RETURN"))
    private void nw$reg(Runnable l, appeng.helpers.externalstorage.GenericStackInv.Mode m, int size, CallbackInfo ci) {
        IfaceLedger.register(this);
    }

    @Unique private long nw$sum() { return nw$stored(); }

    /** is this inventory's LOCAL guard lock held by the current thread? (null = not locally guarded / field not cached) */
    @Unique private String nw$heldNow() {
        if (!((Object) this instanceof ChestGuard.LocalLockHolder h)) return "n/a";
        ReentrantLock l = h.nw$localLock();
        return l == null ? "nolock" : String.valueOf(l.isHeldByCurrentThread());
    }

    /** measured write under the inventory's guard (same lock as every guarded accessor; none in pinned mode) */
    @Unique private void nw$write(boolean outer, Runnable op) {
        ReentrantLock p = ChestGuard.enter(this);
        try {
            long before = nw$sum(), obs0 = nw$observed.get();
            op.run();
            // writes of THIS inventory made by re-entrant operations during op (listener callbacks) measured themselves
            long nested = nw$observed.get() - obs0;
            long d = nw$sum() - before - nested;
            nw$observed.addAndGet(d);
            if (outer) { nw$claimed.addAndGet(d); IfaceLedger.moved(d); }
            synchronized (nw$writers) {
                if (nw$writers.size() >= 6) nw$writers.pollFirst();
                nw$writers.addLast(Thread.currentThread().getName() + "@" + (System.nanoTime() / 1000) + "us d=" + d + (outer ? " outer" : " nested")
                        + " held=" + nw$heldNow());
            }
        } finally {
            ChestGuard.exit(p);
        }
    }

    @WrapMethod(method = "setStack(ILappeng/api/stacks/GenericStack;)V")
    private void nw$l0(int slot, GenericStack s, Operation<Void> op) {
        boolean outer = IfaceLedger.enter(this);
        try { nw$write(outer, () -> op.call(slot, s)); } finally { IfaceLedger.exit(this); }
    }

    @WrapMethod(method = "clear()V")
    private void nw$l1(Operation<Void> op) {
        boolean outer = IfaceLedger.enter(this);
        try { nw$write(outer, () -> op.call()); } finally { IfaceLedger.exit(this); }
    }

    @WrapMethod(method = "readFromTag(Lnet/minecraft/nbt/ListTag;)V")
    private void nw$l2(net.minecraft.nbt.ListTag t, Operation<Void> op) {
        boolean outer = IfaceLedger.enter(this);
        try { nw$write(outer, () -> op.call(t)); } finally { IfaceLedger.exit(this); }
    }

    @Unique private long nw$api(boolean in, Actionable mode, java.util.function.LongSupplier op) {
        boolean outer = IfaceLedger.enter(this);
        ReentrantLock p = outer ? ChestGuard.enter(this) : null;   // measure the call's own effect under the same lock
        try {
            long before = outer ? nw$sum() : 0, claimed0 = nw$claimed.get();
            long r = op.getAsLong();
            if (outer) {
                long measured = nw$sum() - before;
                // + claims of re-entrant operations on this inventory during the call (listener callbacks)
                long expect = (mode == Actionable.MODULATE ? (in ? r : -r) : 0) + (nw$claimed.get() - claimed0);
                if (measured != expect) {
                    String w; synchronized (nw$writers) { w = String.join(" | ", nw$writers); }
                    IfaceLedger.callMismatch(this, (in ? "insert " : "extract ") + mode + " r=" + r + " callStartUs=" + (System.nanoTime() / 1000)
                            + " lockHeld=" + nw$heldNow() + " lastWriters=[" + w + "]", expect, measured);
                }
            }
            if (outer && mode == Actionable.MODULATE && r != 0) {
                long d = in ? r : -r;
                if (in && IfaceLedger.TEST_LOSE_ONE && r > 1 && IfaceLedger.TEST_DONE.compareAndSet(false, true)) nw$loseOne();
                nw$claimed.addAndGet(d);
                IfaceLedger.moved(d);
            }
            return r;
        } finally { ChestGuard.exit(p); IfaceLedger.exit(this); }
    }

    /** TEST-ONLY negative control: one unit vanishes from the array without any write funnel (must show as -1). */
    @Unique private void nw$loseOne() {
        for (int i = 0; i < stacks.length; i++) {
            GenericStack g = stacks[i];
            if (g != null && g.amount() > 1) { stacks[i] = new GenericStack(g.what(), g.amount() - 1); return; }
        }
    }

    /** Listener callbacks (InterfaceLogic.onStorageChanged → updatePlan → network → possibly this same inventory again)
     *  are separate logical operations: they get a fresh outermost context. */
    @WrapMethod(method = "onChange()V")
    private void nw$listener(Operation<Void> op) {
        Object ctx = IfaceLedger.suspend();
        try { op.call(); } finally { IfaceLedger.resume(ctx); }
    }

    @WrapMethod(method = "insert(ILappeng/api/stacks/AEKey;JLappeng/api/config/Actionable;)J")
    private long nw$l3(int slot, AEKey w, long a, Actionable m, Operation<Long> op) { return nw$api(true, m, () -> op.call(slot, w, a, m)); }

    @WrapMethod(method = "extract(ILappeng/api/stacks/AEKey;JLappeng/api/config/Actionable;)J")
    private long nw$l4(int slot, AEKey w, long a, Actionable m, Operation<Long> op) { return nw$api(false, m, () -> op.call(slot, w, a, m)); }

    @WrapMethod(method = "insert(Lappeng/api/stacks/AEKey;JLappeng/api/config/Actionable;Lappeng/api/networking/security/IActionSource;)J")
    private long nw$l5(AEKey w, long a, Actionable m, IActionSource s, Operation<Long> op) { return nw$api(true, m, () -> op.call(w, a, m, s)); }

    @WrapMethod(method = "extract(Lappeng/api/stacks/AEKey;JLappeng/api/config/Actionable;Lappeng/api/networking/security/IActionSource;)J")
    private long nw$l6(AEKey w, long a, Actionable m, IActionSource s, Operation<Long> op) { return nw$api(false, m, () -> op.call(w, a, m, s)); }
}
