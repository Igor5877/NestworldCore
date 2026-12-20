package net.nestworld.compat.cucumber.testkit;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.brigadier.arguments.StringArgumentType;
import io.netty.buffer.Unpooled;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import net.minecraft.commands.Commands;
import net.minecraft.core.BlockPos;
import net.minecraft.core.NonNullList;
import net.minecraft.core.RegistryAccess;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.player.StackedContents;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.ClickType;
import net.minecraft.world.inventory.ContainerLevelAccess;
import net.minecraft.world.inventory.CraftingContainer;
import net.minecraft.world.inventory.CraftingMenu;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.crafting.CraftingRecipe;
import net.minecraft.world.item.crafting.Ingredient;
import net.minecraft.world.item.crafting.Recipe;
import net.minecraft.world.item.crafting.RecipeManager;
import net.minecraft.world.item.crafting.RecipeType;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.common.util.FakePlayer;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.event.AddReloadListenerEvent;
import net.minecraftforge.event.OnDatapackSyncEvent;
import net.minecraftforge.event.RegisterCommandsEvent;
import net.minecraftforge.event.TagsUpdatedEvent;
import net.minecraftforge.event.server.ServerStartedEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.loading.FMLPaths;
import net.minecraftforge.registries.ForgeRegistries;

/**
 * TEST-ONLY probe for CUCUMBER-TAGS-001. Everything it does to recipes happens on /nwcuprobe commands, after the
 * server finished loading, i.e. after the code under test already resolved and cached what it resolves on its own.
 */
@Mod("nestworld_cucumber_probe")
public final class CucumberProbe {
    static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    static final AtomicLong reloadStarts = new AtomicLong(), tagsUpdated = new AtomicLong(), reloadSyncs = new AtomicLong(),
            joinSyncs = new AtomicLong();
    static volatile long lastReloadStartMs, lastTagsUpdatedMs, lastReloadSyncMs, serverStartedMs;
    static final String[] METALS = {"platinum", "aluminum"};
    static final List<String> CONTROL_TAGS = List.of("forge:silicon", "forge:ingots/graphite", "forge:dusts/saltpeter",
            "forge:ingots/platinum", "forge:ingots/aluminum", "forge:ingots/mithril", "forge:ingots/brass", "forge:gems/peridot");

    public CucumberProbe() {
        MinecraftForge.EVENT_BUS.addListener(this::onCommands);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, (AddReloadListenerEvent e) -> {
            reloadStarts.incrementAndGet();
            lastReloadStartMs = System.currentTimeMillis();
            WriterTrace.LOG.info("NWCUPROBE MARK reload-start n={} thread={}", reloadStarts, Thread.currentThread().getName());
        });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, (TagsUpdatedEvent e) -> {
            if (!e.shouldUpdateStaticData()) return;
            tagsUpdated.incrementAndGet();
            lastTagsUpdatedMs = System.currentTimeMillis();
            WriterTrace.LOG.info("NWCUPROBE MARK tags-updated n={} cause={}", tagsUpdated, e.getUpdateCause());
        });
        MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, (OnDatapackSyncEvent e) -> {
            if (e.getPlayer() == null) {
                reloadSyncs.incrementAndGet();
                lastReloadSyncMs = System.currentTimeMillis();
                WriterTrace.LOG.info("NWCUPROBE MARK reload-sync n={}", reloadSyncs);
            } else joinSyncs.incrementAndGet();
        });
        MinecraftForge.EVENT_BUS.addListener((ServerStartedEvent e) -> {
            serverStartedMs = System.currentTimeMillis();
            WriterTrace.LOG.info("NWCUPROBE MARK server-started {}", WriterTrace.summary());
        });
    }

    private void onCommands(RegisterCommandsEvent e) {
        e.getDispatcher().register(Commands.literal("nwcuprobe").requires(s -> s.hasPermission(2))
                .then(Commands.literal("state").executes(c -> {
                    c.getSource().sendSuccess(() -> Component.literal("NWCUPROBE-STATE reloadStarts=" + reloadStarts + " tagsUpdated="
                            + tagsUpdated + " reloadSyncs=" + reloadSyncs + " joinSyncs=" + joinSyncs + " started=" + (serverStartedMs > 0)
                            + " " + WriterTrace.summary()), false);
                    return 1;
                }))
                .then(Commands.literal("check").then(Commands.argument("label", StringArgumentType.word()).executes(c -> {
                    String label = StringArgumentType.getString(c, "label");
                    String res;
                    try {
                        res = check(c.getSource().getServer(), label);
                    } catch (Throwable t) {
                        WriterTrace.LOG.error("NWCUPROBE check failed", t);
                        res = "NWCUPROBE-CHECK ERROR " + t;
                    }
                    String out = res;
                    c.getSource().sendSuccess(() -> Component.literal(out), false);
                    return 1;
                }))));
    }

    // ------------------------------------------------------------------------------------------------------------------
    static Path outDir() throws Exception {
        Path p = Path.of(System.getProperty("nwcuprobe.out", FMLPaths.GAMEDIR.get().resolve("nwcuprobe").toString()));
        Files.createDirectories(p);
        return p;
    }

    static String id(Item i) {
        ResourceLocation rl = ForgeRegistries.ITEMS.getKey(i);
        return rl == null ? "?" : rl.toString();
    }

    static Item item(String id) {
        return ForgeRegistries.ITEMS.getValue(new ResourceLocation(id));
    }

    static JsonObject stackJson(ItemStack s) {
        JsonObject o = new JsonObject();
        o.addProperty("item", s.isEmpty() ? "minecraft:air" : id(s.getItem()));
        o.addProperty("count", s.isEmpty() ? 0 : s.getCount());
        if (s.hasTag()) o.addProperty("nbt", s.getTag().toString());
        return o;
    }

    /** Grid layouts: index list in a 3x3 (or 2x2 when w==2) grid. */
    record Grid(String name, int w, String expected, Map<Integer, String> cells, boolean positive) {}

    static List<Grid> grids() {
        List<Grid> g = new ArrayList<>();
        int[] ring = {0, 1, 2, 3, 5, 6, 7, 8};
        int[][] squares = {{0, 1, 3, 4}, {1, 2, 4, 5}, {3, 4, 6, 7}, {4, 5, 7, 8}};
        for (String m : METALS) {
            String ess = "mysticalagriculture:" + m + "_essence", chunk = "exdeorum:" + m + "_ore_chunk", ore = "ftbmaterials:" + m + "_stone_ore";
            Map<Integer, String> r = new TreeMap<>();
            for (int i : ring) r.put(i, ess);
            g.add(new Grid(m + "_essence_ring", 3, ore, r, true));
            for (int q = 0; q < 4; q++) {
                Map<Integer, String> c = new TreeMap<>();
                for (int i : squares[q]) c.put(i, chunk);
                g.add(new Grid(m + "_chunks_pos" + q, 3, ore, c, true));
            }
            Map<Integer, String> p2 = new TreeMap<>();
            for (int i = 0; i < 4; i++) p2.put(i, chunk);
            g.add(new Grid(m + "_chunks_inventory2x2", 2, ore, p2, true));
            // negatives
            Map<Integer, String> seven = new TreeMap<>(r);
            seven.remove(8);
            g.add(new Grid(m + "_NEG_7_essence", 3, ore, seven, false));
            Map<Integer, String> full = new TreeMap<>(r);
            full.put(4, ess);
            g.add(new Grid(m + "_NEG_center_filled", 3, ore, full, false));
            Map<Integer, String> three = new TreeMap<>();
            for (int i : new int[]{0, 1, 3}) three.put(i, chunk);
            g.add(new Grid(m + "_NEG_3_chunks", 3, ore, three, false));
        }
        Map<Integer, String> mix = new TreeMap<>();
        mix.put(0, "exdeorum:platinum_ore_chunk"); mix.put(1, "exdeorum:aluminum_ore_chunk");
        mix.put(3, "exdeorum:aluminum_ore_chunk"); mix.put(4, "exdeorum:platinum_ore_chunk");
        g.add(new Grid("NEG_mixed_chunks", 3, "*", mix, false));
        Map<Integer, String> mixRing = new TreeMap<>();
        int k = 0;
        for (int i : ring) mixRing.put(i, (k++ % 2 == 0) ? "mysticalagriculture:platinum_essence" : "mysticalagriculture:aluminum_essence");
        g.add(new Grid("NEG_mixed_ring", 3, "*", mixRing, false));
        return g;
    }

    /** Minimal CraftingContainer for listing matches (no menu, no side effects). */
    static final class Grid3 implements CraftingContainer {
        final int w, h;
        final NonNullList<ItemStack> items;
        Grid3(int w, int h) { this.w = w; this.h = h; items = NonNullList.withSize(w * h, ItemStack.EMPTY); }
        @Override public int getWidth() { return w; }
        @Override public int getHeight() { return h; }
        @Override public List<ItemStack> getItems() { return List.copyOf(items); }
        @Override public int getContainerSize() { return items.size(); }
        @Override public boolean isEmpty() { return items.stream().allMatch(ItemStack::isEmpty); }
        @Override public ItemStack getItem(int i) { return items.get(i); }
        @Override public ItemStack removeItem(int i, int n) { return items.get(i).split(n); }
        @Override public ItemStack removeItemNoUpdate(int i) { ItemStack s = items.get(i); items.set(i, ItemStack.EMPTY); return s; }
        @Override public void setItem(int i, ItemStack s) { items.set(i, s); }
        @Override public void setChanged() {}
        @Override public boolean stillValid(Player p) { return true; }
        @Override public void clearContent() { items.replaceAll(x -> ItemStack.EMPTY); }
        @Override public void fillStackedContents(StackedContents c) { for (ItemStack s : items) c.accountSimpleStack(s); }
    }

    static String check(MinecraftServer server, String label) throws Exception {
        long t0 = System.nanoTime();
        ServerLevel level = server.overworld();
        RegistryAccess ra = server.registryAccess();
        RecipeManager rm = server.getRecipeManager();
        JsonObject report = new JsonObject();
        report.addProperty("label", label);
        report.addProperty("timeMs", System.currentTimeMillis());
        report.addProperty("probeState", "reloadStarts=" + reloadStarts + " tagsUpdated=" + tagsUpdated + " reloadSyncs=" + reloadSyncs);
        report.addProperty("writerTrace", WriterTrace.summary());
        report.addProperty("addonPresent", ModList.get().isLoaded("nestworld_compat_cucumber"));
        Path cfg = FMLPaths.CONFIGDIR.get().resolve("cucumber-tags.json");
        report.add("config", configState(cfg));

        List<CraftingRecipe> crafting = rm.getAllRecipesFor(RecipeType.CRAFTING);
        report.addProperty("craftingRecipes", crafting.size());
        report.addProperty("allRecipes", rm.getRecipes().size());

        // 1. grids: all matches + getRecipeFor + real menu craft
        int pass = 0, fail = 0;
        JsonArray gridsOut = new JsonArray();
        FakePlayer fp = FakePlayerFactory.get(level, new GameProfile(UUID.nameUUIDFromBytes("nwcuprobe".getBytes()), "[nwcuprobe]"));
        StringBuilder brief = new StringBuilder();
        for (Grid g : grids()) {
            JsonObject go = new JsonObject();
            go.addProperty("grid", g.name());
            go.addProperty("expected", g.positive() ? g.expected() : "none of the 4 target outputs");
            Grid3 c = new Grid3(g.w(), g.w());
            g.cells().forEach((i, it) -> c.setItem(i, new ItemStack(item(it))));
            JsonArray matches = new JsonArray();
            int targetMatches = 0;
            for (CraftingRecipe r : crafting) {
                boolean m;
                try { m = r.matches(c, level); } catch (Throwable t) { continue; }
                if (!m) continue;
                JsonObject mo = new JsonObject();
                mo.addProperty("id", r.getId().toString());
                ResourceLocation ser = ForgeRegistries.RECIPE_SERIALIZERS.getKey(r.getSerializer());
                mo.addProperty("serializer", ser == null ? "?" : ser.toString());
                ItemStack a = r.assemble(c, ra);
                mo.add("assemble", stackJson(a));
                mo.addProperty("isSpecial", r.isSpecial());
                JsonArray rem = new JsonArray();
                for (ItemStack s : r.getRemainingItems(c)) if (!s.isEmpty()) rem.add(stackJson(s));
                mo.add("remaining", rem);
                matches.add(mo);
                if (isTargetOre(a)) targetMatches++;
            }
            go.add("matches", matches);
            Optional<CraftingRecipe> chosen = rm.getRecipeFor(RecipeType.CRAFTING, c, level);
            go.addProperty("getRecipeFor", chosen.map(r -> r.getId().toString()).orElse("none"));
            ItemStack chosenOut = chosen.map(r -> r.assemble(c, ra)).orElse(ItemStack.EMPTY);
            go.add("getRecipeForOutput", stackJson(chosenOut));
            boolean ok;
            if (g.positive()) {
                JsonObject single = menuCraft(fp, level, g, 1, false);
                JsonObject bulk = menuCraft(fp, level, g, 16, true);
                go.add("menuSingle", single);
                go.add("menuShift16", bulk);
                ok = matches.size() == 1 && chosenOut.getCount() == 1 && id(chosenOut.getItem()).equals(g.expected())
                        && single.get("ok").getAsBoolean() && bulk.get("ok").getAsBoolean();
            } else {
                ok = targetMatches == 0 && !isTargetOre(chosenOut);
            }
            go.addProperty("pass", ok);
            if (ok) pass++; else fail++;
            brief.append(g.name()).append('=').append(ok ? "ok" : "FAIL(" + matches.size() + "m," + id(chosenOut.getItem()) + ")").append(' ');
            gridsOut.add(go);
        }
        report.add("grids", gridsOut);
        report.addProperty("gridPass", pass);
        report.addProperty("gridFail", fail);

        // 2. packet round trip (same serializer code a joining client decodes with)
        report.add("packet", packetCheck(rm, ra));
        // 3. every Cucumber tag recipe vs an independent reference (original rules on bound tags, no writes)
        report.add("tagRecipes", tagRecipeCheck(rm, ra, cfg));
        // 4. downstream ore processing recipes (presence only)
        report.add("oreProcessing", oreProcessing(rm, ra));
        // 5. active recipe id list (sorted) + interesting recipes
        List<String> ids = new ArrayList<>();
        for (Recipe<?> r : rm.getRecipes()) ids.add(r.getId() + "\t" + key(r));
        ids.sort(null);
        Path dir = outDir();
        Files.write(dir.resolve(label + "-active-recipes.tsv"), ids, StandardCharsets.UTF_8);
        report.addProperty("checkMs", (System.nanoTime() - t0) / 1_000_000);
        Files.writeString(dir.resolve(label + ".json"), GSON.toJson(report), StandardCharsets.UTF_8);
        JsonObject pk = report.getAsJsonObject("packet");
        JsonObject tr = report.getAsJsonObject("tagRecipes");
        return "NWCUPROBE-CHECK " + label + " grids pass=" + pass + " fail=" + fail + " | packetMismatch=" + pk.get("mismatch")
                + " packetErrors=" + pk.get("errors") + " | tagRecipes=" + tr.get("total") + " refMismatch=" + tr.get("mismatch")
                + " cachedEmpty=" + tr.get("cachedEmpty") + " | config=" + report.getAsJsonObject("config").get("state")
                + " | " + brief.toString().trim();
    }

    static String key(Recipe<?> r) {
        ResourceLocation t = ForgeRegistries.RECIPE_TYPES.getKey(r.getType());
        return t == null ? "?" : t.toString();
    }

    static boolean isTargetOre(ItemStack s) {
        if (s.isEmpty()) return false;
        String i = id(s.getItem());
        return i.equals("ftbmaterials:platinum_stone_ore") || i.equals("ftbmaterials:aluminum_stone_ore");
    }

    /** Real crafting through vanilla menus with a fake player: single PICKUP take or QUICK_MOVE (shift-click) bulk. */
    static JsonObject menuCraft(FakePlayer fp, ServerLevel level, Grid g, int perSlot, boolean shift) {
        JsonObject o = new JsonObject();
        fp.getInventory().clearContent();
        AbstractContainerMenu menu;
        int first;
        if (g.w() == 2) {
            menu = fp.inventoryMenu;
            first = 1;
        } else {
            menu = new CraftingMenu(0, fp.getInventory(), ContainerLevelAccess.create(level, BlockPos.ZERO));
            first = 1;
        }
        int inputs = 0;
        for (Map.Entry<Integer, String> e : g.cells().entrySet()) {
            menu.getSlot(first + e.getKey()).set(new ItemStack(item(e.getValue()), perSlot));
            inputs += perSlot;
        }
        ItemStack preview = menu.getSlot(0).getItem().copy();
        o.add("resultSlot", stackJson(preview));
        menu.clicked(0, 0, shift ? ClickType.QUICK_MOVE : ClickType.PICKUP, fp);
        int got = 0;
        String gotItem = "minecraft:air";
        ItemStack carried = menu.getCarried();
        if (!carried.isEmpty()) { got += carried.getCount(); gotItem = id(carried.getItem()); }
        for (int i = 0; i < fp.getInventory().getContainerSize(); i++) {
            ItemStack s = fp.getInventory().getItem(i);
            if (!s.isEmpty()) { got += s.getCount(); gotItem = id(s.getItem()); }
        }
        int left = 0;
        for (Integer i : g.cells().keySet()) left += menu.getSlot(first + i).getItem().getCount();
        int expectedOps = perSlot;
        boolean ok = gotItem.equals(g.expected()) && got == expectedOps && left == 0;
        o.addProperty("inputsPlaced", inputs);
        o.addProperty("outputItem", gotItem);
        o.addProperty("outputCount", got);
        o.addProperty("inputsLeftInGrid", left);
        o.addProperty("ok", ok);
        // clean up: nothing leaves the probe
        menu.setCarried(ItemStack.EMPTY);
        for (Integer i : g.cells().keySet()) menu.getSlot(first + i).set(ItemStack.EMPTY);
        menu.getSlot(0).set(ItemStack.EMPTY);
        fp.getInventory().clearContent();
        return o;
    }

    static JsonObject packetCheck(RecipeManager rm, RegistryAccess ra) {
        JsonObject o = new JsonObject();
        int errors = 0, compared = 0, mismatch = 0;
        JsonArray bad = new JsonArray();
        try {
            ClientboundUpdateRecipesPacket pkt = new ClientboundUpdateRecipesPacket(rm.getRecipes());
            FriendlyByteBuf buf = new FriendlyByteBuf(Unpooled.buffer());
            pkt.write(buf);
            o.addProperty("bytes", buf.readableBytes());
            ClientboundUpdateRecipesPacket back = new ClientboundUpdateRecipesPacket(buf);
            Map<ResourceLocation, Recipe<?>> decoded = new HashMap<>();
            for (Recipe<?> r : back.getRecipes()) decoded.put(r.getId(), r);
            o.addProperty("decodedRecipes", decoded.size());
            for (Recipe<?> r : rm.getRecipes()) {
                boolean interesting = isCucumberTag(r) || isTargetOre(safeResult(r, ra));
                if (!interesting) continue;
                compared++;
                Recipe<?> d = decoded.get(r.getId());
                ItemStack s = safeResult(r, ra), c = d == null ? null : safeResult(d, ra);
                if (c == null || !ItemStack.isSameItemSameTags(s, c) || s.getCount() != c.getCount()) {
                    mismatch++;
                    JsonObject b = new JsonObject();
                    b.addProperty("id", r.getId().toString());
                    b.add("server", stackJson(s));
                    b.add("packet", c == null ? null : stackJson(c));
                    bad.add(b);
                }
            }
        } catch (Throwable t) {
            errors++;
            o.addProperty("error", t.toString());
            WriterTrace.LOG.error("NWCUPROBE packet round trip failed", t);
        }
        o.addProperty("compared", compared);
        o.addProperty("mismatch", mismatch);
        o.addProperty("errors", errors);
        o.add("mismatches", bad);
        return o;
    }

    static ItemStack safeResult(Recipe<?> r, RegistryAccess ra) {
        try { return r.getResultItem(ra); } catch (Throwable t) { return ItemStack.EMPTY; }
    }

    static boolean isCucumberTag(Recipe<?> r) {
        String n = r.getClass().getName();
        return n.equals("com.blakebr0.cucumber.crafting.recipe.ShapedTagRecipe") || n.equals("com.blakebr0.cucumber.crafting.recipe.ShapelessTagRecipe");
    }

    static Object field(Object o, String name) {
        try {
            Field f = o.getClass().getDeclaredField(name);
            f.setAccessible(true);
            return f.get(o);
        } catch (ReflectiveOperationException e) {
            return null;
        }
    }

    /** Independent reference: Cucumber's rules applied sequentially on the now-bound tags, reading (never writing) the file. */
    static JsonObject tagRecipeCheck(RecipeManager rm, RegistryAccess ra, Path cfg) throws Exception {
        JsonObject o = new JsonObject();
        JsonObject file = null;
        try { file = JsonParser.parseString(Files.readString(cfg)).getAsJsonObject(); } catch (Throwable ignored) {}
        List<String> prio = modPriorities();
        int total = 0, mismatch = 0, cachedEmpty = 0, uncached = 0;
        JsonArray bad = new JsonArray();
        JsonObject control = new JsonObject();
        Method au = null;
        try {
            au = Class.forName("com.blakebr0.cucumber.compat.almostunified.AlmostUnifiedAdapter").getMethod("getPreferredItemForTag", String.class);
        } catch (Throwable ignored) {}
        for (Recipe<?> r : rm.getRecipes()) {
            if (!isCucumberTag(r)) continue;
            Object resolver = field(r, "outputResolver");
            if (resolver == null || !resolver.getClass().getName().endsWith("OutputResolver$Tag")) continue;
            total++;
            String tag = (String) field(resolver, "tag");
            int count = (Integer) field(resolver, "count");
            ItemStack cached = (ItemStack) field(r, "output");
            if (cached == null) uncached++;
            ItemStack actual = safeResult(r, ra);
            if (actual.isEmpty()) cachedEmpty++;
            // reference
            Item ref = null;
            String source;
            if (au != null && (ref = (Item) au.invoke(null, tag)) != null) source = "AU";
            else {
                String v = file != null && file.has(tag) && file.get(tag).isJsonPrimitive() ? file.get(tag).getAsString() : null;
                if (v != null && !v.isEmpty() && !"null".equalsIgnoreCase(v)) {
                    ref = item(v);
                    source = "CONFIG";
                    if ((ref == null || ref == Items.AIR) && autoRefresh()) { ref = fromTag(tag, prio); source = "FORGE_TAG(refresh)"; }
                } else { ref = fromTag(tag, prio); source = file == null ? "FORGE_TAG(file unreadable)" : "FORGE_TAG"; }
            }
            ItemStack want = ref == null || ref == Items.AIR ? ItemStack.EMPTY : new ItemStack(ref, count);
            boolean same = ItemStack.isSameItemSameTags(want, actual) && want.getCount() == actual.getCount();
            if (!same) {
                mismatch++;
                if (bad.size() < 200) {
                    JsonObject b = new JsonObject();
                    b.addProperty("id", r.getId().toString());
                    b.addProperty("tag", tag);
                    b.add("recipe", stackJson(actual));
                    b.add("reference", stackJson(want));
                    b.addProperty("refSource", source);
                    bad.add(b);
                }
            }
            if (CONTROL_TAGS.contains(tag) && !control.has(tag)) {
                JsonObject c = new JsonObject();
                c.add("recipe", stackJson(actual));
                c.add("reference", stackJson(want));
                c.addProperty("refSource", source);
                c.addProperty("exampleRecipe", r.getId().toString());
                control.add(tag, c);
            }
        }
        for (String t : CONTROL_TAGS) if (!control.has(t)) {
            JsonObject c = new JsonObject();
            Item fromTag = fromTag(t, prio);
            c.addProperty("noRecipeUsesThisTag", true);
            c.addProperty("tagPick", fromTag == Items.AIR ? "minecraft:air (empty tag)" : id(fromTag));
            control.add(t, c);
        }
        o.addProperty("total", total);
        o.addProperty("uncachedBeforeCheck", uncached);
        o.addProperty("cachedEmpty", cachedEmpty);
        o.addProperty("mismatch", mismatch);
        o.add("mismatches", bad);
        o.add("controlTags", control);
        return o;
    }

    @SuppressWarnings("unchecked")
    static List<String> modPriorities() {
        try {
            Class<?> mc = Class.forName("com.blakebr0.cucumber.config.ModConfigs");
            Object v = mc.getField("MOD_TAG_PRIORITIES").get(null);
            return (List<String>) v.getClass().getMethod("get").invoke(v);
        } catch (Throwable t) { return List.of(); }
    }

    static boolean autoRefresh() {
        try {
            Class<?> mc = Class.forName("com.blakebr0.cucumber.config.ModConfigs");
            Object v = mc.getField("AUTO_REFRESH_TAG_ENTRIES").get(null);
            return (Boolean) v.getClass().getMethod("get").invoke(v);
        } catch (Throwable t) { return true; }
    }

    static Item fromTag(String tag, List<String> mods) {
        var tags = ForgeRegistries.ITEMS.tags();
        if (tags == null) return Items.AIR;
        return tags.getTag(ItemTags.create(new ResourceLocation(tag))).stream().min((item1, item2) -> {
            ResourceLocation id1 = ForgeRegistries.ITEMS.getKey(item1);
            int index1 = id1 != null ? mods.indexOf(id1.getNamespace()) : -1;
            ResourceLocation id2 = ForgeRegistries.ITEMS.getKey(item2);
            int index2 = id2 != null ? mods.indexOf(id2.getNamespace()) : -1;
            return index1 > index2 ? 1 : (index1 == -1 ? 0 : -1);
        }).orElse(Items.AIR);
    }

    static JsonObject configState(Path cfg) {
        JsonObject o = new JsonObject();
        try {
            byte[] b = Files.readAllBytes(cfg);
            o.addProperty("bytes", b.length);
            o.addProperty("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(b)));
            try {
                com.google.gson.stream.JsonReader r = new com.google.gson.stream.JsonReader(new java.io.StringReader(new String(b, StandardCharsets.UTF_8)));
                r.setLenient(false);
                JsonElement e = com.google.gson.internal.Streams.parse(r);
                if (r.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) throw new IllegalStateException("trailing data");
                o.addProperty("state", "valid");
                o.addProperty("keys", e.getAsJsonObject().size());
                o.add("content", e);
            } catch (Throwable t) {
                o.addProperty("state", "CORRUPT");
                o.addProperty("error", t.toString());
                o.addProperty("raw", new String(b, StandardCharsets.UTF_8));
            }
        } catch (Throwable t) {
            o.addProperty("state", "MISSING");
            o.addProperty("error", t.toString());
        }
        return o;
    }

    /** Recipes (any type) whose ingredients accept 1 stone ore or 1 dust of the two metals — presence/ids only. */
    static JsonObject oreProcessing(RecipeManager rm, RegistryAccess ra) {
        JsonObject o = new JsonObject();
        for (String m : METALS) {
            for (String in : new String[]{"ftbmaterials:" + m + "_stone_ore", "ftbmaterials:" + m + "_dust"}) {
                Item it = item(in);
                if (it == null || it == Items.AIR) continue;
                ItemStack st = new ItemStack(it);
                JsonArray arr = new JsonArray();
                for (Recipe<?> r : rm.getRecipes()) {
                    boolean uses = false;
                    try {
                        for (Ingredient ing : r.getIngredients()) if (ing.test(st)) { uses = true; break; }
                    } catch (Throwable ignored) {}
                    if (!uses) continue;
                    JsonObject x = new JsonObject();
                    x.addProperty("id", r.getId().toString());
                    x.addProperty("type", key(r));
                    x.add("result", stackJson(safeResult(r, ra)));
                    arr.add(x);
                }
                o.add(in, arr);
            }
        }
        return o;
    }
}
