package net.nestworld.inspector.gui.game;

import java.util.ArrayDeque;
import java.util.List;
import java.util.concurrent.Executor;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.resources.language.I18n;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientChatReceivedEvent;
import net.nestworld.inspector.binding.InspectorClient;
import net.nestworld.inspector.client.ClientInspector;
import net.nestworld.inspector.gui.Host;
import net.nestworld.inspector.gui.logic.Terrain;
import net.nestworld.inspector.sdk.Inspector;
import net.nestworld.inspector.sdk.world.WorldObject;

/** The game's answers to the panel's questions. Everything here happens on the client thread. */
@OnlyIn(Dist.CLIENT)
final class GameHost implements Host {
    private static final int HEARD = 100, LONGEST = 600;

    private record Heard(long at, String text) {}

    final PanelConfig config = new PanelConfig();
    final Pictures pictures = new Pictures();
    final Ground ground = new Ground(pictures);
    final WorldMark mark = new WorldMark();
    private final Minecraft mc = Minecraft.getInstance();
    private final ArrayDeque<Heard> heard = new ArrayDeque<>();

    /** Lines of the game itself (a server's answers to commands), never what players say. */
    void hear(ClientChatReceivedEvent.System e) {
        if (e.isOverlay()) return;
        String s = ChatFormatting.stripFormatting(e.getMessage().getString());
        if (s == null || s.isBlank()) return;
        for (String l : s.split("\n")) heard.add(new Heard(now(), l.length() > LONGEST ? l.substring(0, LONGEST) : l));
        while (heard.size() > HEARD) heard.removeFirst();
    }

    void forget() {
        heard.clear();
        ground.forget();
        mark.clear();
    }

    @Override public String translate(String key, Object... args) { return I18n.get(key, args); }
    @Override public boolean hasTranslation(String key) { return I18n.exists(key); }
    @Override public String locale() { return "uk_ua".equals(mc.getLanguageManager().getSelected()) ? "uk_ua" : "en_us"; }
    @Override public long now() { return System.currentTimeMillis(); }

    @Override
    public String key(String what) {
        KeyMapping k = what.equals("open") ? ClientInspector.OPEN : ClientInspector.OVERLAY;
        return k.isUnbound() ? "" : k.getTranslatedKeyMessage().getString();
    }

    @Override public Inspector network() { return InspectorClient.get(); }
    @Override public Executor client() { return mc; }

    @Override
    public Here here() {
        return mc.player == null || mc.level == null ? null
                : new Here(mc.level.dimension().location().toString(), mc.player.getX(), mc.player.getY(), mc.player.getZ(), mc.player.getYRot());
    }

    @Override public void click() { mc.getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1)); }
    @Override public void copy(String text) { mc.keyboardHandler.setClipboard(text); }
    @Override public String paste() { return mc.keyboardHandler.getClipboard(); }
    @Override public List<String> chat(long since) { return heard.stream().filter(h -> h.at >= since).map(Heard::text).toList(); }
    @Override public String image(String id, byte[] png) { return pictures.png(id, png); }

    @Override public Terrain terrain() { return mc.level == null ? null : ground; }

    @Override
    public Seen seen(String dimension, int x, int y, int z) {
        BlockPos p = new BlockPos(x, y, z);
        if (mc.level == null || !mc.level.dimension().location().toString().equals(dimension) || !mc.level.hasChunkAt(p)) return null;
        BlockEntity b = mc.level.getBlockEntity(p);
        return new Seen(mc.level.getBlockState(p).getBlock().getName().getString(), b == null ? "" : String.valueOf(BuiltInRegistries.BLOCK_ENTITY_TYPE.getKey(b.getType())));
    }

    /** Whoever wants to see something in the world wants the panel out of the way; the line above the hotbar says where to look. */
    @Override
    public void highlight(WorldObject o) {
        mark.toggle(o);
        double[] c = mark.centre();
        if (!mark.shows(o) || c == null || mc.player == null) return;
        mc.setScreen(null);
        double dx = c[0] - mc.player.getX(), dz = c[1] - mc.player.getZ();
        mc.gui.setOverlayMessage(Component.translatable("nestworld_inspector.gui.lit." + side(dx, dz, mc.player.getYRot()), String.valueOf(Math.round(Math.sqrt(dx * dx + dz * dz)))), false);
    }

    /** Where to turn to see a place that far east and south, looking along {@code yaw} (0 = south, 90 = west). */
    static String side(double dx, double dz, float yaw) {
        if (dx * dx + dz * dz < 4) return "here";
        double a = Math.toDegrees(Math.atan2(-dx, dz)) - yaw;
        a -= 360 * Math.floor((a + 180) / 360);
        return Math.abs(a) <= 45 ? "ahead" : Math.abs(a) >= 135 ? "behind" : a > 0 ? "right" : "left";
    }

    @Override public boolean highlighted(WorldObject o) { return mark.shows(o); }
    @Override public boolean openNearby() { return ClientInspector.openMachines(); }
    @Override public String pref(String key, String fallback) { return config.get(key, fallback); }
    @Override public void keep(String key, String value) { config.set(key, value); }

    // ------------------------------------------------------------------ text size

    /** Screen pixels per canvas pixel: as large as the page still fits comfortably, moved by the player's own choice. */
    int scale() {
        int w = mc.getWindow().getWidth(), h = mc.getWindow().getHeight();
        return Math.max(1, Math.min(most(w, h), best(w, h, (int) Math.round(mc.getWindow().getGuiScale())) + moved()));
    }

    static int best(int w, int h, int game) {
        int s = Math.max(1, Math.min(w / 760, h / 420));
        if (s == 1 && w >= 2 * 620 && h >= 2 * 350) s = 2;
        return Math.max(1, Math.min(s, game));
    }

    /** Beyond this a page has no room left. */
    static int most(int w, int h) { return Math.max(1, Math.min(w / 480, h / 270)); }

    private int moved() {
        try {
            return Integer.parseInt(pref("zoom", "0"));
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    @Override
    public boolean zoom(int by) {
        int before = scale();
        int w = mc.getWindow().getWidth(), h = mc.getWindow().getHeight(), to = before + by;
        if (to < 1 || to > most(w, h)) return false;
        keep("zoom", String.valueOf(to - best(w, h, (int) Math.round(mc.getWindow().getGuiScale()))));
        return true;
    }

    @Override public void close() { if (mc.screen instanceof HubScreen s) s.onClose(); }
}
