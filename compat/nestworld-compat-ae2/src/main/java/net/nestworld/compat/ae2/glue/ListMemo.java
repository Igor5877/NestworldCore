package net.nestworld.compat.ae2.glue;

import appeng.api.stacks.AEKey;
import appeng.api.stacks.KeyCounter;
import appeng.api.storage.MEStorage;
import appeng.me.cells.BasicCellInventory;
import appeng.me.storage.CompositeStorage;
import appeng.me.storage.DriveWatcher;
import appeng.me.storage.MEInventoryHandler;
import appeng.me.storage.NetworkStorage;
import appeng.util.prioritylist.DefaultPriorityList;
import appeng.util.prioritylist.FuzzyPriorityList;
import appeng.util.prioritylist.IPartitionList;
import appeng.util.prioritylist.PrecisePriorityList;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import it.unimi.dsi.fastutil.objects.Object2LongMap;
import java.io.InputStream;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.LongAdder;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.ModList;
import net.nestworld.compat.ae2.cost.mixin.DelegatingMEInventoryListMemoAccessor;
import net.nestworld.compat.ae2.cost.mixin.MEInventoryHandlerListMemoAccessor;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

/**
 * LIST-MEMO (AE2-COST: full-network getAvailableStacks, 14.3 % of MAIN on the fresh rig with MM cache; flag
 * -Dnestworld.compatAe2.listMemo=true, default off).
 *
 * <p>Stock (AE2 15.4.10/11 + appliedenhancements 1.1.2 with enable_listing_limit_bypass=true, as on live): for every mount
 * in priority order NetworkStorage lists the mount into a FRESH local KeyCounter, refreshes the mount's infinite flag, then
 * merges the local counter into the output entry by entry ({@code get}/{@code add}/{@code set}, mergeAvailable).
 *
 * <p>Here, for mounts whose listing is a pure function of versioned state (handler {MEInventoryHandler, DriveWatcher,
 * StorageBusInventory} over leaf {CompositeStorage, BasicCellInventory}, exact classes), the local counter's iteration
 * sequence is remembered together with a signature (handler/leaf identity, partition list identity, filter flags, leaf
 * version bumped after every content change, leaf rebuild/lazy-load state). When the signature is unchanged the remembered
 * sequence is merged into the output with exactly the stock operations in exactly the stock order; therefore the
 * output's contents AND its iteration order (watcher order, fuzzy results, terminal lists) are identical by construction.
 * The infinite flag is recomputed on every call (stock refresh). Every other mount, every off-main call, and bypass=false
 * go through the stock chain.
 *
 * <p>Fail-closed contract (checked once): AE2 15.4.10/11, appliedenhancements 1.1.2, the audited collectAvailableStacks
 * bytecode, exactly two wrappers on the call site (ours OUTER, appliedenhancements inner). Verify
 * (-Dnestworld.compatAe2.listMemoVerify=N): every N-th hit re-lists the mount and compares the sequence (key identity,
 * amount, order), and compares our replay with appliedenhancements' stock wrapper on fresh outputs; the first difference
 * disables the memo for the run. Negative controls: -Dnestworld.compatAe2.listMemo.negctl=cell|composite suppress the
 * version bump of that leaf kind (a missed change MUST be detected by verify).
 */
public final class ListMemo {
    public static final boolean ON = Boolean.getBoolean("nestworld.compatAe2.listMemo");
    static final int VERIFY = Integer.getInteger("nestworld.compatAe2.listMemoVerify", 0);
    static final String NEGCTL = System.getProperty("nestworld.compatAe2.listMemo.negctl", "");
    public static final boolean NEG_CELL = "cell".equals(NEGCTL);
    public static final boolean NEG_COMPOSITE = "composite".equals(NEGCTL);

    /** appliedenhancements 1.1.2 NetworkStorageMixin.appliedenhancements$collectAvailableStacks (sha a11fa8ea…). */
    static final String AUDITED = "178:com/appliedenhancements/Config.ENABLE_INFINITE_STORAGE_LIMIT_BYPASS 182:net/minecraftforge/common/ForgeConfigSpec$BooleanValue.get 192:java/lang/Boolean 182:java/lang/Boolean.booleanValue 154 25v3 5 189:java/lang/Object 89 3 25v1 83 89 4 25v2 83 185:com/llamalad7/mixinextras/injector/wrapoperation/Operation.call 87 177 187:appeng/api/stacks/KeyCounter 89 183:appeng/api/stacks/KeyCounter.<init> 58v4 25v3 5 189:java/lang/Object 89 3 25v1 83 89 4 25v4 83 185:com/llamalad7/mixinextras/injector/wrapoperation/Operation.call 87 25v0 25v1 182:com/appliedenhancements/mixin/NetworkStorageMixin.appliedenhancements$refreshInfiniteStorage 54v5 25v4 182:appeng/api/stacks/KeyCounter.iterator 58v6 25v6 185:java/util/Iterator.hasNext 153 25v6 185:java/util/Iterator.next 192:it/unimi/dsi/fastutil/objects/Object2LongMap$Entry 58v7 25v7 185:it/unimi/dsi/fastutil/objects/Object2LongMap$Entry.getKey 192:appeng/api/stacks/AEKey 58v8 25v7 185:it/unimi/dsi/fastutil/objects/Object2LongMap$Entry.getLongValue 55v9 22v9 9 148 157 25v2 25v8 182:appeng/api/stacks/KeyCounter.get 18:? 148 153 25v2 25v8 22v9 182:appeng/api/stacks/KeyCounter.add 167 25v2 25v8 25v2 25v8 182:appeng/api/stacks/KeyCounter.get 22v9 21v5 184:com/appliedenhancements/storage/InfiniteStorageAmounts.mergeAvailable 182:appeng/api/stacks/KeyCounter.set 167 177";
    static final String THEIRS = "appliedenhancements$collectAvailableStacks";
    static final String OURS = "nestworld$listMemo";

    static final LongAdder visits = new LongAdder(), hit = new LongAdder(), missNew = new LongAdder(), missChanged = new LongAdder(),
            missUnstable = new LongAdder(), ineligible = new LongAdder(), offMain = new LongAdder(), bypassOff = new LongAdder(),
            contractOff = new LongAdder(), replayedKeys = new LongAdder(), listedKeys = new LongAdder(), verifyOk = new LongAdder(),
            mismatch = new LongAdder();
    static volatile boolean disabled;
    static volatile String reason = "not called";
    private static volatile int contract;               // 0 unknown, 1 ok, -1 failed (fail closed)
    private static volatile String contractDetail = "not evaluated";
    private static int verifyTick;                      // main thread only
    private static final Memo SIG = new Memo();         // main thread only
    private static final IdentityHashMap<Class<?>, Object[]> ineligibleBy = new IdentityHashMap<>(); // main thread only: {long[] n, String chain}
    private static final IdentityHashMap<Class<?>, String> NAMES = new IdentityHashMap<>();

    private ListMemo() { }

    public static boolean mayUse() { return ON && !disabled && Ae2Compat.onMainThread(); }

    static final class Memo {
        Object top, leaf, plist, ident;
        int flags;
        long version;
        AEKey[] keys;
        long[] amts;
        int n;

        boolean sameSig(Memo o) {
            return top == o.top && leaf == o.leaf && plist == o.plist && ident == o.ident && flags == o.flags && version == o.version;
        }

        void copySig(Memo o) { top = o.top; leaf = o.leaf; plist = o.plist; ident = o.ident; flags = o.flags; version = o.version; }
    }

    /** Resolved once; any failure ⇒ contract fails closed. */
    static final class H {
        static final MethodHandle REFRESH, MERGE;
        static final ForgeConfigSpec.BooleanValue BYPASS;
        static final Class<?> STORAGE_BUS_INV;
        static final String ERROR;
        static {
            MethodHandle r = null, m = null; ForgeConfigSpec.BooleanValue b = null; Class<?> sbi = null; String err = null;
            try {
                ClassLoader cl = NetworkStorage.class.getClassLoader();
                Method rm = NetworkStorage.class.getDeclaredMethod("appliedenhancements$refreshInfiniteStorage", MEStorage.class);
                rm.setAccessible(true);
                r = MethodHandles.lookup().unreflect(rm).asType(MethodType.methodType(boolean.class, NetworkStorage.class, MEStorage.class));
                Class<?> amounts = Class.forName("com.appliedenhancements.storage.InfiniteStorageAmounts", true, cl);
                m = MethodHandles.publicLookup().findStatic(amounts, "mergeAvailable",
                        MethodType.methodType(long.class, long.class, long.class, boolean.class));
                Class<?> config = Class.forName("com.appliedenhancements.Config", true, cl);
                b = (ForgeConfigSpec.BooleanValue) config.getField("ENABLE_INFINITE_STORAGE_LIMIT_BYPASS").get(null);
                sbi = Class.forName("appeng.parts.storagebus.StorageBusPart$StorageBusInventory", false, cl);
                if (b == null) err = "bypass config value null";
            } catch (Throwable t) {
                err = t.toString();
            }
            REFRESH = r; MERGE = m; BYPASS = b; STORAGE_BUS_INV = sbi; ERROR = err;
        }
    }

    public static void visit(NetworkStorage ns, IdentityHashMap<MEStorage, Object> map, MEStorage storage, KeyCounter output,
            Operation<Void> original) {
        if (map == null || disabled || !Ae2Compat.onMainThread()) {
            if (ON && !disabled) offMain.increment();
            original.call(storage, output);
            return;
        }
        if (!contractOk()) { contractOff.increment(); original.call(storage, output); return; }
        if (!H.BYPASS.get()) { bypassOff.increment(); original.call(storage, output); return; }
        visits.increment();
        Memo sig = SIG;
        boolean eligible = sign(storage, sig);
        Memo m = (Memo) map.get(storage);
        if (eligible && m != null && m.sameSig(sig)) {
            hit.increment();
            if (VERIFY > 0 && ++verifyTick >= VERIFY) {
                verifyTick = 0;
                verifyHit(ns, storage, m, output, original);
                return;
            }
            boolean inf = refresh(ns, storage);
            replay(m, output, inf);
            replayedKeys.add(m.n);
            return;
        }
        // Miss: exactly appliedenhancements' collectAvailableStacks body (bytecode audited), recording the local sequence.
        KeyCounter local = new KeyCounter();
        storage.getAvailableStacks(local);
        Memo rec = null;
        if (eligible) {
            Memo after = new Memo();
            if (sign(storage, after) && after.sameSig(sig)) rec = after;  // seqlock: no change completed during the read
        }
        boolean inf = refresh(ns, storage);
        AEKey[] keys = rec != null ? new AEKey[Math.max(4, local.size())] : null;
        long[] amts = rec != null ? new long[keys.length] : null;
        int i = 0;
        for (Object2LongMap.Entry<AEKey> e : local) {
            AEKey key = e.getKey();
            long amount = e.getLongValue();
            if (keys != null) {
                if (i == keys.length) { keys = Arrays.copyOf(keys, i * 2); amts = Arrays.copyOf(amts, i * 2); }
                keys[i] = key; amts[i] = amount; i++;
            }
            merge(output, key, amount, inf);
        }
        listedKeys.add(i);
        if (rec != null) {
            rec.keys = keys; rec.amts = amts; rec.n = i;
            map.put(storage, rec);
            (m == null ? missNew : missChanged).increment();
        } else if (eligible) {
            missUnstable.increment();
        } else {
            ineligible.increment();
            Object[] slot = ineligibleBy.get(storage.getClass());
            if (slot == null) ineligibleBy.put(storage.getClass(), slot = new Object[]{new long[1], chain(storage)});
            ((long[]) slot[0])[0]++;
        }
    }

    static void replay(Memo m, KeyCounter output, boolean inf) {
        AEKey[] keys = m.keys;
        long[] amts = m.amts;
        for (int i = 0, n = m.n; i < n; i++) merge(output, keys[i], amts[i], inf);
    }

    /** appliedenhancements 1.1.2 merge step, operation for operation. */
    static void merge(KeyCounter output, AEKey key, long amount, boolean inf) {
        if (amount <= 0L) {
            if (output.get(key) != Long.MAX_VALUE) output.add(key, amount);
        } else {
            output.set(key, mergeAvailable(output.get(key), amount, inf));
        }
    }

    static long mergeAvailable(long current, long add, boolean inf) {
        try {
            return (long) H.MERGE.invokeExact(current, add, inf);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    static boolean refresh(NetworkStorage ns, MEStorage storage) {
        try {
            return (boolean) H.REFRESH.invokeExact(ns, storage);
        } catch (RuntimeException | Error e) {
            throw e;
        } catch (Throwable t) {
            throw new IllegalStateException(t);
        }
    }

    /** Signature of a mount whose listing is a pure function of it; false ⇒ not memoizable now. */
    static boolean sign(MEStorage st, Memo s) {
        s.top = st;
        Class<?> c = st.getClass();
        Object leaf;
        if (c == MEInventoryHandler.class || c == DriveWatcher.class || c == H.STORAGE_BUS_INV) {
            MEInventoryHandlerListMemoAccessor h = (MEInventoryHandlerListMemoAccessor) st;
            if (h.nw$lmReentered()) return false;
            boolean filter = h.nw$lmFilterAvailable();
            IPartitionList pl = h.nw$lmPartitionList();
            if (filter) {
                Class<?> pc = pl == null ? null : pl.getClass();
                if (pc != DefaultPriorityList.class && pc != FuzzyPriorityList.class && pc != PrecisePriorityList.class) return false;
            }
            s.plist = pl;
            s.flags = (filter ? 1 : 0) | (h.nw$lmAllowExtraction() ? 2 : 0) | ((h.nw$lmMode() == null ? 7 : h.nw$lmMode().ordinal()) << 2);
            leaf = ((DelegatingMEInventoryListMemoAccessor) st).nw$lmDelegate();
        } else {
            s.plist = null;
            s.flags = -1;
            leaf = st;
        }
        s.leaf = leaf;
        if (leaf == null) return false;
        Class<?> lc = leaf.getClass();
        if (lc != CompositeStorage.class && lc != BasicCellInventory.class) return false;
        ListVersioned v = (ListVersioned) leaf;
        if (!v.nw$lmListable()) return false;
        s.ident = v.nw$lmIdentity();
        s.version = v.nw$listVersion();
        return true;
    }

    static void verifyHit(NetworkStorage ns, MEStorage storage, Memo m, KeyCounter output, Operation<Void> original) {
        KeyCounter local = new KeyCounter();
        storage.getAvailableStacks(local);
        String diff = diffSeq(m, local);
        boolean inf = refresh(ns, storage);
        if (diff == null) {
            KeyCounter mine = new KeyCounter(), stock = new KeyCounter();
            replay(m, mine, inf);
            original.call(storage, stock);
            diff = diffCounters(mine, stock);
            if (diff != null) diff = "replay != appliedenhancements stock on a fresh output: " + diff;
        } else {
            diff = "stale memo: " + diff;
        }
        if (diff == null) verifyOk.increment();
        else fail(diff + " @ " + chain(storage) + " v=" + m.version);
        for (Object2LongMap.Entry<AEKey> e : local) merge(output, e.getKey(), e.getLongValue(), inf);  // stock result
        listedKeys.add(local.size());
    }

    static String diffSeq(Memo m, KeyCounter fresh) {
        int i = 0;
        for (Object2LongMap.Entry<AEKey> e : fresh) {
            if (i >= m.n) return "fresh has more entries than memo (" + m.n + ")";
            if (e.getKey() != m.keys[i]) return "key/order differs at #" + i + ": memo " + m.keys[i] + " fresh " + e.getKey();
            if (e.getLongValue() != m.amts[i]) return "amount differs at #" + i + " " + e.getKey() + ": memo " + m.amts[i] + " fresh " + e.getLongValue();
            i++;
        }
        return i == m.n ? null : "memo has more entries (" + m.n + ") than fresh (" + i + ")";
    }

    static String diffCounters(KeyCounter a, KeyCounter b) {
        Iterator<Object2LongMap.Entry<AEKey>> ia = a.iterator(), ib = b.iterator();
        int i = 0;
        while (ia.hasNext() && ib.hasNext()) {
            Object2LongMap.Entry<AEKey> x = ia.next(), y = ib.next();
            if (x.getKey() != y.getKey() || x.getLongValue() != y.getLongValue())
                return "#" + i + " ours " + x.getKey() + "=" + x.getLongValue() + " stock " + y.getKey() + "=" + y.getLongValue();
            i++;
        }
        return ia.hasNext() == ib.hasNext() ? null : "length differs after #" + i;
    }

    static void fail(String why) {
        mismatch.increment();
        if (disabled) return;
        disabled = true;
        reason = "DISABLED: " + why;
        Ae2Compat.LOG.warn("[nestworld-compat-ae2] LIST-MEMO verify mismatch, memo disabled for this run: {}", why);
    }

    static String chain(MEStorage st) {
        String top = name(st.getClass());
        if (st instanceof MEInventoryHandler) {
            Object d = ((DelegatingMEInventoryListMemoAccessor) st).nw$lmDelegate();
            return top + ">" + (d == null ? "null" : name(d.getClass()));
        }
        return top;
    }

    private static String name(Class<?> c) {
        String n = NAMES.get(c);
        if (n == null) { n = c.getName().substring(c.getName().lastIndexOf('.') + 1); NAMES.put(c, n); }
        return n;
    }

    static boolean contractOk() {
        int c = contract;
        if (c != 0) return c > 0;
        synchronized (ListMemo.class) {
            if (contract != 0) return contract > 0;
            List<String> problems = new ArrayList<>();
            try {
                String ae2 = ModList.get().getModContainerById("ae2").map(x -> x.getModInfo().getVersion().toString()).orElse("absent");
                String ae = ModList.get().getModContainerById("appliedenhancements").map(x -> x.getModInfo().getVersion().toString()).orElse("absent");
                if (!ae2.equals("15.4.10") && !ae2.equals("15.4.11") && !ae2.equals("15.4.12")) problems.add("ae2 " + ae2);
                if (!ae.equals("1.1.2") && !ae.equals("1.1.2-forge")) problems.add("appliedenhancements " + ae);
                if (H.ERROR != null) problems.add("resolve: " + H.ERROR);
                int ours = 0, theirs = 0, other = 0;
                for (Method m : NetworkStorage.class.getDeclaredMethods()) {
                    Class<?>[] p = m.getParameterTypes();
                    if (p.length < 3 || p[0] != MEStorage.class || p[1] != KeyCounter.class || p[2] != Operation.class) continue;
                    if (m.getName().contains("$mixinextras$bridge$")) continue;
                    if (m.getName().contains(OURS)) ours++;
                    else if (m.getName().endsWith(THEIRS)) theirs++;
                    else other++;
                }
                if (ours != 1 || theirs != 1 || other != 0) problems.add("wrappers ours=" + ours + " appliedenhancements=" + theirs + " other=" + other);
                boolean inner = StackWalker.getInstance().walk(s -> s.limit(16).anyMatch(f -> f.getMethodName().endsWith(THEIRS)));
                if (inner) problems.add("our wrapper is INSIDE appliedenhancements' (must be outer)");
                String fp = auditedFingerprint();
                if (!AUDITED.equals(fp)) problems.add("collectAvailableStacks bytecode != audited: " + fp);
                for (Class<?> k : new Class<?>[]{DriveWatcher.class, H.STORAGE_BUS_INV})
                    if (k != null) for (Method m : k.getDeclaredMethods())
                        if (m.getName().equals("getAvailableStacks")) problems.add(k.getSimpleName() + " overrides getAvailableStacks");
            } catch (Throwable t) {
                problems.add("check threw " + t);
            }
            contractDetail = problems.isEmpty() ? "OK (ae2 + appliedenhancements 1.1.2 audited, ours outer)" : "FAILED " + problems;
            contract = problems.isEmpty() ? 1 : -1;
            if (!problems.isEmpty()) reason = "contract failed (stock path)";
            else reason = "active";
            Ae2Compat.LOG.info("[nestworld-compat-ae2] LIST-MEMO contract: {}", contractDetail);
            return contract > 0;
        }
    }

    static String auditedFingerprint() throws Exception {
        ClassNode cn = new ClassNode();
        try (InputStream in = ListMemo.class.getClassLoader().getResourceAsStream("com/appliedenhancements/mixin/NetworkStorageMixin.class")) {
            if (in == null) return "unreadable";
            new ClassReader(in).accept(cn, 0);
        }
        for (MethodNode m : cn.methods) {
            if (!m.name.endsWith("collectAvailableStacks")) continue;
            StringBuilder sb = new StringBuilder();
            for (AbstractInsnNode n : m.instructions) {
                int op = n.getOpcode();
                if (op < 0) continue;
                if (sb.length() > 0) sb.append(' ');
                sb.append(op);
                if (n instanceof VarInsnNode v) sb.append('v').append(v.var);
                else if (n instanceof MethodInsnNode mi) sb.append(':').append(mi.owner).append('.').append(mi.name);
                else if (n instanceof TypeInsnNode ti) sb.append(':').append(ti.desc);
                else if (n instanceof FieldInsnNode fi) sb.append(':').append(fi.owner).append('.').append(fi.name);
                else if (op == Opcodes.BIPUSH || op == Opcodes.SIPUSH || op == Opcodes.LDC) sb.append(":?");
            }
            return sb.toString();
        }
        return "method missing";
    }

    public static String summary() {
        long v = visits.sum(), h = hit.sum();
        StringBuilder b = new StringBuilder("listMemo ").append(ON ? "ON" : "OFF (flag)")
                .append(" verify=").append(VERIFY).append(NEGCTL.isEmpty() ? "" : " NEGCTL=" + NEGCTL)
                .append(" contract=").append(contractDetail).append(" state=").append(reason)
                .append(" visits=").append(v).append(" hit=").append(h)
                .append(String.format(" (%.1f%%)", v == 0 ? 0.0 : 100.0 * h / v))
                .append(" missNew=").append(missNew.sum()).append(" missChanged=").append(missChanged.sum())
                .append(" missUnstable=").append(missUnstable.sum()).append(" ineligible=").append(ineligible.sum())
                .append(" offMain=").append(offMain.sum()).append(" bypassOff=").append(bypassOff.sum())
                .append(" contractOff=").append(contractOff.sum())
                .append(" replayedKeys=").append(replayedKeys.sum()).append(" listedKeys=").append(listedKeys.sum())
                .append(" verifyOk=").append(verifyOk.sum()).append(" mismatch=").append(mismatch.sum());
        if (!ineligibleBy.isEmpty()) {
            b.append(" ineligibleBy={");
            new ArrayList<>(ineligibleBy.values()).stream().sorted((x, y) -> Long.compare(((long[]) y[0])[0], ((long[]) x[0])[0])).limit(8)
                    .forEach(e -> b.append(e[1]).append('=').append(((long[]) e[0])[0]).append(' '));
            b.append('}');
        }
        return b.toString();
    }

    public static String reset() {
        for (LongAdder a : new LongAdder[]{visits, hit, missNew, missChanged, missUnstable, ineligible, offMain, bypassOff, contractOff,
                replayedKeys, listedKeys, verifyOk, mismatch}) a.reset();
        ineligibleBy.clear();
        return "listMemo counters reset";
    }
}
