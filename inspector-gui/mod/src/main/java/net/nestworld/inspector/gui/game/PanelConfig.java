package net.nestworld.inspector.gui.game;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.common.ForgeConfigSpec;
import net.minecraftforge.fml.ModLoadingContext;
import net.minecraftforge.fml.config.ModConfig;

/** Small choices of this player (last page, chart lines, own command templates, text size), kept by Forge's client config. */
@OnlyIn(Dist.CLIENT)
final class PanelConfig {
    private static final ForgeConfigSpec SPEC;
    private static final ForgeConfigSpec.ConfigValue<List<? extends String>> KEPT;

    static {
        ForgeConfigSpec.Builder b = new ForgeConfigSpec.Builder();
        KEPT = b.comment("What the Inspector panel remembers between two starts of the game. Written by the panel itself; nothing of a server is stored here.")
                .defineListAllowEmpty("panel", List.of(), o -> o instanceof String s && s.indexOf('=') > 0);
        SPEC = b.build();
    }

    private final Map<String, String> values = new TreeMap<>();
    private boolean loaded, changed;

    static void register() { ModLoadingContext.get().registerConfig(ModConfig.Type.CLIENT, SPEC); }

    private void load() {
        if (loaded || !SPEC.isLoaded()) return;
        loaded = true;
        for (String s : KEPT.get()) values.putIfAbsent(s.substring(0, s.indexOf('=')), s.substring(s.indexOf('=') + 1));
    }

    String get(String key, String fallback) {
        load();
        return values.getOrDefault(key, fallback);
    }

    void set(String key, String value) {
        load();
        if (!value.equals(values.put(key, value))) changed = true;
    }

    /** Written when the panel closes, not at every press. */
    void save() {
        if (!changed || !SPEC.isLoaded()) return;
        changed = false;
        List<String> l = new ArrayList<>();
        values.forEach((k, v) -> l.add(k + "=" + v));
        KEPT.set(l);
        KEPT.save();
    }
}
