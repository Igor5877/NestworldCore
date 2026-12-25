package net.nestworld.inspector.gui.game;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;

/** What the panel shows as pictures: images of help articles and the ground of the map. The least used are freed. */
@OnlyIn(Dist.CLIENT)
final class Pictures {
    private static final int KEPT = 160, SIDE = 2048;

    record Picture(ResourceLocation id, DynamicTexture texture, int w, int h) {}

    private final Map<String, Picture> all = new LinkedHashMap<>(32, .75f, true);

    /** Null when the bytes are not an image the game can show. */
    String png(String name, byte[] png) {
        String key = "png:" + name;
        if (all.containsKey(key)) return key;
        try {
            NativeImage i = NativeImage.read(new ByteArrayInputStream(png));
            if (i.getWidth() > SIDE || i.getHeight() > SIDE) { i.close(); return null; }
            put(key, i);
            return key;
        } catch (IOException | RuntimeException e) {
            return null;
        }
    }

    /** Takes the image over: it is closed together with its texture. */
    Picture put(String key, NativeImage i) {
        drop(key);
        DynamicTexture t = new DynamicTexture(i);
        Picture p = new Picture(Minecraft.getInstance().getTextureManager().register("nestworld_inspector", t), t, i.getWidth(), i.getHeight());
        all.put(key, p);
        for (Iterator<Picture> old = all.values().iterator(); all.size() > KEPT && old.hasNext(); ) {
            Picture o = old.next();
            old.remove();
            free(o);
        }
        return p;
    }

    Picture get(String key) { return all.get(key); }

    void drop(String key) {
        Picture p = all.remove(key);
        if (p != null) free(p);
    }

    void clear() {
        all.values().forEach(Pictures::free);
        all.clear();
    }

    private static void free(Picture p) { Minecraft.getInstance().getTextureManager().release(p.id); }
}
