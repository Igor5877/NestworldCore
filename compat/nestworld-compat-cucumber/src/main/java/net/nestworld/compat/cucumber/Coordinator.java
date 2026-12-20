package net.nestworld.compat.cucumber;

import com.blakebr0.cucumber.compat.almostunified.AlmostUnifiedAdapter;
import com.blakebr0.cucumber.config.ModConfigs;
import com.blakebr0.cucumber.crafting.OutputResolver;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Collectors;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.tags.TagManager;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraftforge.common.crafting.conditions.ConditionContext;
import net.minecraftforge.common.crafting.conditions.ICondition;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.registries.ForgeRegistries;
import net.nestworld.compat.cucumber.core.Generation;
import net.nestworld.compat.cucumber.core.GenerationRegistry;
import net.nestworld.compat.cucumber.core.TagConfig;
import net.nestworld.compat.cucumber.core.TagConfigStore;
import net.nestworld.compat.cucumber.gate.GateState;
import net.nestworld.compat.cucumber.mixin.OutputResolverTagAccessor;
import org.apache.logging.log4j.LogManager;
import org.apache.logging.log4j.Logger;

/**
 * Reload coordinator: owns the generations and the config file. Only {@link #onReloadStart}, {@link #onTagsUpdated},
 * {@link #onSync} and {@link #flush} touch the file, all on the thread that applies resources / runs the server.
 * Recipe workers and Netty only look up immutable data and record decisions in their generation.
 */
public final class Coordinator {
    static final Logger LOG = LogManager.getLogger("nestworld-compat-cucumber");
    public static final String RUN_ID = System.getProperty("nestworld.compatCucumber.runId", Long.toHexString(System.currentTimeMillis()));
    private static final Set<String> TRACE = Set.of(System.getProperty("nestworld.compatCucumber.trace", "").split(","))
            .stream().filter(s -> !s.isBlank()).collect(Collectors.toUnmodifiableSet());
    private static final int KEEP_OLD = 2;
    private static final List<String> REQUIRED_MIXINS = List.of("TagMapperMixin", "OutputResolverTagAccessor",
            "ShapedTagRecipeMixin", "ShapelessTagRecipeMixin", "ShapedTagSerializerMixin", "ShapelessTagSerializerMixin");

    private static TagConfigStore store;
    public static final AtomicLong bypassCalls = new AtomicLong(), directReloadCalls = new AtomicLong(),
            cacheRepairs = new AtomicLong(), traceLines = new AtomicLong();
    private static final Map<String, String> SUMMARIES = new ConcurrentHashMap<>();
    private static volatile String lastSave = "none";
    private static boolean mixinsVerified;

    private Coordinator() {}

    private static final Generation.Env<Item> ENV = new Generation.Env<>() {
        @Override public Item almostUnified(String tag) { return AlmostUnifiedAdapter.getPreferredItemForTag(tag); }
        @Override public Item item(String id) {
            ResourceLocation rl = ResourceLocation.tryParse(id);
            Item i = rl == null ? null : ForgeRegistries.ITEMS.getValue(rl);
            return i == null || i == Items.AIR ? null : i;
        }
        @Override public String id(Item item) {
            if (item == null || item == Items.AIR || !ForgeRegistries.ITEMS.containsValue(item)) return null;
            ResourceLocation rl = ForgeRegistries.ITEMS.getKey(item);
            return rl == null ? null : rl.toString();
        }
        @Override public List<String> modPriorities() { return ModConfigs.MOD_TAG_PRIORITIES.get(); }
        @Override public boolean autoRefresh() { return ModConfigs.AUTO_REFRESH_TAG_ENTRIES.get(); }
        @Override public Item air() { return Items.AIR; }
    };
    private static final GenerationRegistry<Item> REG = new GenerationRegistry<>(KEEP_OLD, ENV);

    static synchronized TagConfigStore store() {
        if (store == null)
            store = new TagConfigStore(FMLPaths.CONFIGDIR.get().resolve("cucumber-tags.json"), TagConfigStore.NO_FAULTS,
                    msg -> LOG.warn("[nestworld-compat-cucumber] {}", msg));
        return store;
    }

    /** AddReloadListenerEvent: a new server-resource load starts (cold start or /reload), before any recipe is parsed. */
    public static synchronized void onReloadStart(AddReloadListenerEvent e) {
        if (!GateState.active) return;
        verifyMixins();
        flush("before-reload");
        TagConfigStore s = store();
        TagConfigStore.Status st = s.load();
        TagManager tm = tagManager(e.getConditionContext());
        Generation<Item> old = REG.preparing();
        Generation<Item> g = REG.begin(s.current(), () -> itemTags(tm));
        if (old != null && old.state == Generation.State.DISCARDED)
            LOG.warn("[nestworld-compat-cucumber] generation {} was never published (failed reload) — discarded, its decisions dropped", old.id);
        LOG.info("[nestworld-compat-cucumber] run {} generation {} PREPARING (config {} keys, sha256 {}, status {})",
                RUN_ID, g.id, s.current().size(), s.currentSha(), st);
    }

    /** All mixins must be in place before the first recipe is parsed; otherwise stop with a diagnosis. */
    private static void verifyMixins() {
        if (mixinsVerified) return;
        for (String cls : List.of("com.blakebr0.cucumber.crafting.TagMapper", "com.blakebr0.cucumber.crafting.OutputResolver$Tag",
                "com.blakebr0.cucumber.crafting.recipe.ShapedTagRecipe", "com.blakebr0.cucumber.crafting.recipe.ShapelessTagRecipe",
                "com.blakebr0.cucumber.crafting.recipe.ShapedTagRecipe$Serializer",
                "com.blakebr0.cucumber.crafting.recipe.ShapelessTagRecipe$Serializer")) {
            try {
                Class.forName(cls, true, Coordinator.class.getClassLoader());
            } catch (ClassNotFoundException ex) {
                throw new IllegalStateException("[nestworld-compat-cucumber] gate ACTIVE but " + cls + " is missing", ex);
            }
        }
        List<String> missing = REQUIRED_MIXINS.stream().filter(m -> !GateState.APPLIED.containsKey(m)).toList();
        if (!missing.isEmpty())
            throw new IllegalStateException("[nestworld-compat-cucumber] gate ACTIVE but mixins not applied: " + missing
                    + " — refusing to run with a partial patch (stop before recipe processing)");
        mixinsVerified = true;
        LOG.info("[nestworld-compat-cucumber] all {} mixins applied: {}", REQUIRED_MIXINS.size(), GateState.APPLIED.keySet());
    }

    private static TagManager tagManager(ICondition.IContext ctx) {
        try {
            Field f = ConditionContext.class.getDeclaredField("tagManager");
            f.setAccessible(true);
            return (TagManager) f.get(ctx);
        } catch (ReflectiveOperationException | ClassCastException ex) {
            throw new IllegalStateException("[nestworld-compat-cucumber] cannot reach the TagManager of this reload", ex);
        }
    }

    /** Item tags of this load, straight from its TagManager result (null while not loaded); members keep tag order. */
    private static Map<String, List<Item>> itemTags(TagManager tm) {
        if (tm == null) return null;
        List<TagManager.LoadResult<?>> results = tm.getResult();
        if (results == null || results.isEmpty()) return null;
        for (TagManager.LoadResult<?> r : results) {
            if (!r.key().equals(Registries.ITEM)) continue;
            Map<String, List<Item>> out = new HashMap<>();
            for (Map.Entry<ResourceLocation, ? extends Collection<? extends Holder<?>>> e : r.tags().entrySet()) {
                List<Item> members = new ArrayList<>(e.getValue().size());
                for (Holder<?> h : e.getValue()) members.add((Item) h.value());
                out.put(e.getKey().toString(), List.copyOf(members));
            }
            return Map.copyOf(out);
        }
        return Map.of();
    }

    /** TagsUpdatedEvent (replaces TagMapper.onTagsUpdated → reloadTagMappings): publish the preparing generation. */
    public static synchronized void onTagsUpdated(TagsUpdatedEvent e) {
        if (!e.shouldUpdateStaticData()) return;
        Generation<Item> g = REG.publish();
        if (g == null) {
            LOG.info("[nestworld-compat-cucumber] TagsUpdatedEvent without a preparing generation (cause {}) — nothing to publish", e.getUpdateCause());
            return;
        }
        flush("publish");
        LOG.info("[nestworld-compat-cucumber] {}", summary(g, "PUBLISHED"));
    }

    /** OnDatapackSyncEvent: before recipes go to players. Verifies the recipe caches of the published generation once. */
    public static synchronized void onSync(RecipeManager rm, boolean reloadSync) {
        Generation<Item> g = REG.published();
        if (g == null || rm == null) return;
        String key = "verified-" + g.id;
        if (SUMMARIES.containsKey(key)) return;
        int tagRecipes = 0, cachedOk = 0, cachedWrong = 0, uncached = 0, otherGen = 0;
        for (Recipe<?> r : rm.getRecipes()) {
            if (!(r instanceof TagRecipeAccess t) || !(t.nw$resolver() instanceof OutputResolver.Tag tag)) continue;
            tagRecipes++;
            if (t.nw$gen() != g.id) otherGen++;
            ItemStack cached = t.nw$cachedOutput();
            if (cached == null) { uncached++; continue; }
            ItemStack want = resolveFor(t.nw$gen(), tag);
            if (want != null && ItemStack.isSameItemSameTags(cached, want) && cached.getCount() == want.getCount()) cachedOk++;
            else {
                cachedWrong++;
                t.nw$resetOutput();
                cacheRepairs.incrementAndGet();
                LOG.warn("[nestworld-compat-cucumber] recipe {} had a cached output {} that differs from generation {} ({}) — cache reset",
                        r.getId(), cached, g.id, want);
            }
        }
        String v = "tagRecipes=" + tagRecipes + " cachedOk=" + cachedOk + " cachedWrong=" + cachedWrong + " uncached=" + uncached
                + " otherGen=" + otherGen + (reloadSync ? " (reload sync)" : " (first join / start)");
        SUMMARIES.put(key, v);
        flush("sync");
        LOG.info("[nestworld-compat-cucumber] generation {} cache check: {}", g.id, v);
    }

    /** Writes every pending decision through the single owner (publish, sync, server start/stop, next reload). */
    public static synchronized void flush(String why) {
        if (!GateState.active) return;
        Map<String, TagConfig.Decision> all = REG.drainForSave();
        if (all.isEmpty()) return;
        TagConfigStore.SaveResult r = store().save(all);
        if (r != TagConfigStore.SaveResult.WRITTEN && r != TagConfigStore.SaveResult.UNCHANGED) REG.returnUnsaved(all);
        lastSave = why + ": " + r + " (" + all.size() + " decisions, sha256 " + store().currentSha() + ")";
        LOG.info("[nestworld-compat-cucumber] save {}", lastSave);
    }

    public static int unsavedCount() {
        return REG.pendingCount();
    }

    /** Generation for a recipe object being constructed now. */
    public static int genForNewRecipe() {
        return REG.genForNew();
    }

    /** Resolution of a tag output for a recipe of generation {@code genId}; null = PENDING (caller must not cache). */
    public static ItemStack resolveFor(int genId, OutputResolver resolver) {
        if (!(resolver instanceof OutputResolver.Tag)) return resolver.resolve();
        OutputResolverTagAccessor a = (OutputResolverTagAccessor) resolver;
        GateState.firstCall("resolveFor");
        Generation.Resolved<Item> r = REG.resolve(genId, a.nw$tag());
        if (r == null) return null;
        trace(genId, a.nw$tag(), r, a.nw$count());
        return r.item() == null || r.item() == Items.AIR ? ItemStack.EMPTY : new ItemStack(r.item(), a.nw$count());
    }

    /** TagMapper.getItemForTag replacement (callers without a recipe: the generation being loaded, else the published one). */
    public static Item itemForTag(String tag) {
        GateState.firstCall("getItemForTag");
        int gen = REG.genForContextless();
        Generation.Resolved<Item> r = REG.resolve(gen, tag);
        if (r != null) trace(gen, tag, r, 1);
        return r == null || r.item() == null ? Items.AIR : r.item();
    }

    private static void trace(int gen, String tag, Generation.Resolved<Item> r, int count) {
        if (TRACE.isEmpty() || !TRACE.contains(tag) || traceLines.incrementAndGet() > 2000) return;
        Thread t = Thread.currentThread();
        Generation<Item> g = REG.get(gen);
        LOG.info("[nestworld-compat-cucumber] TRACE run={} gen={} state={} tag={} thread={}#{} source={} item={} count={}",
                RUN_ID, gen, g == null ? "?" : g.state, tag, t.getName(), t.getId(), r.source(), r.itemId(), count);
    }

    static String summary(Generation<Item> g, String phase) {
        TagConfigStore s = store();
        String sum = "run=" + RUN_ID + " gen=" + g.id + " phase=" + phase + " loadToPublishMs=" + (g.publishedMillis - g.createdMillis)
                + " configKeys=" + s.current().size() + " configSha=" + s.currentSha() + " status=" + s.status()
                + " requests=" + g.requests + " cacheHits=" + g.cacheHits + " pending(early)=" + g.pending
                + " resolved=" + g.cachedCount() + " bySource=" + g.bySource + " byThread=" + g.byThreadKind
                + " unknownTags=" + g.unknownTags.keySet() + " dupDecisions=" + g.duplicateDecisions
                + " writes=" + s.writeAttempts + "/" + s.writeOk + " writeFailed=" + s.writeFailed + " maxWriters=" + s.maxWriters
                + " conflicts=" + s.conflicts + " recoveries=" + s.recoveries + " parseErrors=" + s.parseErrors
                + " unchangedSkips=" + s.unchangedSkips + " bypassCalls=" + bypassCalls + " directReloadCalls=" + directReloadCalls
                 + " staleFallbacks=" + REG.staleFallbacks + " discardedUnpublished=" + REG.discardedUnpublished + " cacheRepairs=" + cacheRepairs + " lastSave=" + lastSave;
        SUMMARIES.put("gen-" + g.id, sum);
        return sum;
    }

    public static synchronized String status() {
        StringBuilder sb = new StringBuilder("nestworld-compat-cucumber 0.1.0 | gate " + GateState.mode + " — " + GateState.reason
                + "\n  applied=" + GateState.APPLIED.keySet() + " foreignTargets=" + GateState.FOREIGN_TARGETS
                + "\n  firstCalls=" + GateState.FIRST_CALL);
        if (!GateState.active) return sb.toString();
        Generation<Item> g = REG.published();
        sb.append("\n  preparing=").append(REG.preparing() == null ? "-" : REG.preparing().id).append(" published=").append(g == null ? "-" : g.id)
                .append(" unsaved=").append(unsavedCount()).append(" storeWritable=").append(store().writable())
                .append(" lastError=").append(store().lastError());
        if (g != null) sb.append("\n  ").append(summary(g, "STATUS"));
        SUMMARIES.forEach((k, v) -> { if (k.startsWith("verified-")) sb.append("\n  ").append(k).append(": ").append(v); });
        return sb.toString();
    }

    /** Implemented by the recipe mixins. */
    public interface TagRecipeAccess {
        int nw$gen();
        OutputResolver nw$resolver();
        ItemStack nw$cachedOutput();
        void nw$resetOutput();
    }
}
