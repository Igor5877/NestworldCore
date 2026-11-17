package net.nestworld.compat.ae2.glue;

import appeng.api.crafting.IPatternDetails;
import appeng.api.crafting.PatternDetailsHelper;
import com.google.common.collect.ImmutableMap;
import java.lang.reflect.Field;
import java.util.Arrays;
import java.util.Collection;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.atomic.LongAdder;
import java.util.function.Supplier;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.level.Level;

/**
 * MM-RECIPE-SET-CACHE (owner 2026-11-17: internal logic may change, input→output must stay stock).
 * molecularmanipulator MolecularAutoCrafter.decode calls RecipeManager.getRecipes() — a fresh HashSet of the WHOLE recipe
 * registry — on every decode, only to compare the set's IDENTITY with its per-tick decoded-pattern cache key (the set's
 * contents are never read; MM raw bytecode sha-pinned by MolecularTokenContract). The fresh set (a) costs the full
 * registry hash/insert every call (~29 % of live MAIN) and (b) defeats MM's own per-tick cache. Here the call site gets the
 * SAME stock-built set as long as the RecipeManager instance and its recipes map are unchanged; the map and every inner map
 * must be Guava ImmutableMaps, so their contents cannot change without replacing the field (reload / replaceRecipes /
 * reflection ⇒ new identity ⇒ rebuild through the stock getter). The final transformed getter must be the native one
 * (RecipeReplayFinalGuard). Verify (-Dnestworld.compatAe2.mmRecipeSetCacheVerify=N): every N-th cache hit rebuilds the stock
 * set and compares contents, and every N-th decode re-decodes the pattern the stock way and compares the result; the first
 * mismatch disables the cache for the run. Flag -Dnestworld.compatAe2.mmRecipeSetCache=true (default off).
 */
public final class MmRecipeSetCache {
    public static final boolean ON = Boolean.getBoolean("nestworld.compatAe2.mmRecipeSetCache");
    static final int VERIFY = Integer.getInteger("nestworld.compatAe2.mmRecipeSetCacheVerify", 0);
    public static final MmRecipeSetCache GLOBAL = new MmRecipeSetCache();
    private static final Field RECIPES;
    private static final String FIELD_DETAIL;
    static {
        Field f = null; String d;
        try {
            f = RecipeManager.class.getDeclaredField("f_44007_");
            f.setAccessible(true); d = "ok";
        } catch (Throwable notSrg) {
            try { f = RecipeManager.class.getDeclaredField("recipes"); f.setAccessible(true); d = "ok(dev)"; }
            catch (Throwable t) { f = null; d = "recipes field unavailable: " + t; }
        }
        RECIPES = f; FIELD_DETAIL = d;
    }
    private static final ClassValue<Boolean> STOCK_GETTER = new ClassValue<>() {
        @Override protected Boolean computeValue(Class<?> c) {
            for (Class<?> k = c; k != null && k != RecipeManager.class; k = k.getSuperclass())
                for (var m : k.getDeclaredMethods())
                    if ((m.getName().equals("m_44051_") || m.getName().equals("getRecipes")) && m.getParameterCount() == 0) return false;
            return true;
        }
    };

    final LongAdder hit = new LongAdder(), miss = new LongAdder(), unsupported = new LongAdder(), verifyOk = new LongAdder(),
            mismatch = new LongAdder(), decodeVerifyOk = new LongAdder(), decodeMismatch = new LongAdder();
    volatile boolean disabled;
    volatile String reason = "not called";
    private volatile Object[] snap;          // {manager, recipesMap, stockSet}
    boolean fxIgnoreIdentity;                // negative-control fixture only
    private final boolean global;

    MmRecipeSetCache() { this(true); }
    MmRecipeSetCache(boolean global) { this.global = global; }

    public static boolean contract() {
        if (!MolecularTokenContract.knownRaw()) return false;               // pinned MM bytecode: set only compared by identity
        return MolecularTokenContract.replayGetter;                          // final transformed getRecipes == native body
    }

    public Collection<Recipe<?>> get(RecipeManager manager, Supplier<Collection<Recipe<?>>> stock) {
        if (disabled || RECIPES == null || manager == null) { unsupported.increment(); return stock.get(); }
        if (global && !contract()) { unsupported.increment(); reason = "contract not proven (" + MolecularTokenContract.replayReason + ")"; return stock.get(); }
        if (!STOCK_GETTER.get(manager.getClass())) { unsupported.increment(); reason = "getter overridden by " + manager.getClass().getName(); return stock.get(); }
        Object outer;
        try { outer = RECIPES.get(manager); } catch (IllegalAccessException e) { unsupported.increment(); return stock.get(); }
        if (!(outer instanceof ImmutableMap<?, ?> map)) { unsupported.increment(); reason = "mutable recipes map " + (outer == null ? null : outer.getClass().getName()); return stock.get(); }
        Object[] s = snap;
        if (s != null && s[0] == manager && (s[1] == outer || fxIgnoreIdentity)) {
            hit.increment();
            @SuppressWarnings("unchecked") Collection<Recipe<?>> cached = (Collection<Recipe<?>>) s[2];
            if (VERIFY > 0 && hit.sum() % VERIFY == 0) {
                Collection<Recipe<?>> fresh = stock.get();
                if (!fresh.equals(cached)) { fail("stale recipe set: cached " + cached.size() + " vs stock " + fresh.size()); return fresh; }
                verifyOk.increment();
            }
            return cached;
        }
        for (Object inner : map.values())
            if (!(inner instanceof ImmutableMap)) { unsupported.increment(); reason = "mutable inner recipe map"; return stock.get(); }
        Collection<Recipe<?>> set = stock.get();
        snap = new Object[]{manager, outer, set};
        miss.increment();
        reason = "active";
        return set;
    }

    void fail(String why) {
        mismatch.increment();
        disabled = true;
        reason = "DISABLED: " + why;
        if (global) Ae2Compat.LOG.error("[nestworld-compat-ae2] MM-RECIPE-SET-CACHE {}", reason);
    }

    private static final LongAdder decodeCalls = new LongAdder();

    /** MM decode RETURN: on sampled calls re-decode the stock way and compare the observable pattern. */
    public static IPatternDetails verifyDecode(IPatternDetails returned, ItemStack stack, Level level) {
        MmRecipeSetCache c = GLOBAL;
        if (VERIFY <= 0 || c.disabled) return returned;
        decodeCalls.increment();
        if (decodeCalls.sum() % VERIFY != 0) return returned;
        if (stack == null || stack.isEmpty() || level == null) return returned;
        IPatternDetails stock;
        try { stock = PatternDetailsHelper.decodePattern(stack, level); } catch (RuntimeException e) { stock = null; }
        if (!samePattern(returned, stock)) { c.decodeMismatch.increment(); c.fail("decode differs for " + stack); return stock; }
        c.decodeVerifyOk.increment();
        return returned;
    }

    static boolean samePattern(IPatternDetails a, IPatternDetails b) {
        if (a == null || b == null) return a == b;
        if (!Objects.equals(a.getDefinition(), b.getDefinition()) || !Arrays.equals(a.getOutputs(), b.getOutputs())) return false;
        var ia = a.getInputs(); var ib = b.getInputs();
        if (ia.length != ib.length) return false;
        for (int i = 0; i < ia.length; i++)
            if (ia[i].getMultiplier() != ib[i].getMultiplier() || !Arrays.equals(ia[i].getPossibleInputs(), ib[i].getPossibleInputs())) return false;
        return a.getClass() == b.getClass();
    }

    public static String summary() {
        MmRecipeSetCache c = GLOBAL;
        return "mmRecipeSetCache " + (ON ? "ON" : "OFF (flag)") + " contract=" + (ON ? contract() : "-") + " field=" + FIELD_DETAIL
                + " hit=" + c.hit.sum() + " miss=" + c.miss.sum() + " unsupported=" + c.unsupported.sum()
                + " verifyEvery=" + VERIFY + " setVerifyOk=" + c.verifyOk.sum() + " decodeVerifyOk=" + c.decodeVerifyOk.sum()
                + " mismatch=" + c.mismatch.sum() + " decodeMismatch=" + c.decodeMismatch.sum() + " disabled=" + c.disabled
                + " reason=" + c.reason;
    }

    /** Negative-control fixture (costFixtures flag): reload detection and stale-set detection on a private manager. */
    public static String fixture(RecipeManager real) {
        StringBuilder out = new StringBuilder("mmRecipeSetCache fixture:");
        try {
            Object outer = RECIPES.get(real);
            if (!(outer instanceof ImmutableMap<?, ?> map) || map.isEmpty()) return out + " real map unsupported";
            RecipeManager rm = new RecipeManager();
            RECIPES.set(rm, outer);
            MmRecipeSetCache c = new MmRecipeSetCache(false);
            Collection<Recipe<?>> a = c.get(rm, rm::getRecipes), b = c.get(rm, rm::getRecipes);
            boolean reuse = a == b && c.miss.sum() == 1 && c.hit.sum() == 1 && a.equals(rm.getRecipes());
            // simulated reload: new immutable map without one recipe
            var builder = ImmutableMap.builder();
            boolean dropped = false;
            for (var e : map.entrySet()) {
                Map<?, ?> inner = (Map<?, ?>) e.getValue();
                if (!dropped && inner.size() > 1) {
                    var ib = ImmutableMap.builder(); boolean skip = true;
                    for (var ie : inner.entrySet()) { if (skip) { skip = false; continue; } ib.put(ie.getKey(), ie.getValue()); }
                    builder.put(e.getKey(), ib.build()); dropped = true;
                } else builder.put(e.getKey(), inner);
            }
            RECIPES.set(rm, builder.build());
            Collection<Recipe<?>> r = c.get(rm, rm::getRecipes);
            boolean reloadDetected = r != a && r.size() == a.size() - 1 && c.miss.sum() == 2;
            // negative control: identity check disabled ⇒ the stale set must be caught by verify
            RECIPES.set(rm, outer);
            c.fxIgnoreIdentity = true;
            long mismatchBefore = c.mismatch.sum();
            Collection<Recipe<?>> stale = c.get(rm, rm::getRecipes);       // identity check off: cached reload set is stale
            boolean verifyFired = c.mismatch.sum() > mismatchBefore;       // sampled verify hit this call (VERIFY divides)
            boolean staleServed = verifyFired ? stale.equals(rm.getRecipes()) : stale == r;   // verify returns the stock set
            boolean caught = verifyFired || !stale.equals(rm.getRecipes()); // what the verify comparison detects
            if (!verifyFired) c.fail("fixture stale");
            boolean disabledAfter = c.disabled;
            out.append(" verifyFiredInline=").append(verifyFired);
            out.append(" reuse=").append(reuse).append(" reloadDetected=").append(reloadDetected)
               .append(" staleServedWithoutIdentityCheck=").append(staleServed).append(" verifyDetectsStale=").append(caught)
               .append(" disablesOnMismatch=").append(disabledAfter)
               .append(reuse && reloadDetected && staleServed && caught && disabledAfter ? " ⇒ PASS" : " ⇒ FAIL");
        } catch (Throwable t) {
            out.append(" error ").append(t);
        }
        return out.toString();
    }
}
