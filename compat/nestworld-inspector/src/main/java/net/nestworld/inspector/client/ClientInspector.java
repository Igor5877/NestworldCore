package net.nestworld.inspector.client;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.HashSet;
import java.util.Set;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.ClientPlayerNetworkEvent;
import net.minecraftforge.client.event.RegisterGuiOverlaysEvent;
import net.minecraftforge.client.event.RegisterKeyMappingsEvent;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.gui.overlay.ForgeGui;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.IEventBus;
import net.nestworld.inspector.model.Fmt;
import net.nestworld.inspector.model.GraphMath;
import net.nestworld.inspector.model.InspectorModel;
import net.nestworld.inspector.model.Views;
import net.nestworld.inspector.net.ClientChannel;
import net.nestworld.inspector.net.Wire;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.lwjgl.glfw.GLFW;
import org.slf4j.Logger;

/**
 * Client glue: key bindings, connection lifecycle, the polling schedule, the world overlay and the HUD line.
 * Everything here runs on the client main thread. Data logic lives in {@link InspectorModel} (unit-tested).
 */
@OnlyIn(Dist.CLIENT)
public final class ClientInspector {
    private ClientInspector() {}

    private static final Logger LOG = com.mojang.logging.LogUtils.getLogger();
    static final KeyMapping OPEN = new KeyMapping("key.nestworld_inspector.open", InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_O, "key.categories.nestworld_inspector");
    static final KeyMapping OVERLAY = new KeyMapping("key.nestworld_inspector.overlay", InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F7, "key.categories.nestworld_inspector");

    /** Overlay modes cycled by the overlay key: off → regions (load colour) → regions + block entities → off. */
    public enum Overlay { OFF, REGIONS, BLOCK_ENTITIES }

    public static final InspectorModel MODEL = new InspectorModel(ClientInspector::send);
    static Overlay overlay = Overlay.OFF;
    static boolean screenOpen;
    private static long lastNearMs;

    public static void init(IEventBus modBus) {
        ClientChannel.register(ClientInspector::onFrameBytes);
        modBus.addListener((RegisterKeyMappingsEvent e) -> { e.register(OPEN); e.register(OVERLAY); });
        modBus.addListener((RegisterGuiOverlaysEvent e) -> e.registerAboveAll("nwinspect_hud", ClientInspector::renderHud));
        MinecraftForge.EVENT_BUS.addListener(ClientInspector::onClientTick);
        MinecraftForge.EVENT_BUS.addListener(ClientInspector::onRender);
        // singleplayer / LAN host: the integrated server shares this JVM's channel registry (it would look "present"
        // although no Core answers), so it is treated as a server without the inspector
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingIn e) -> {
            if (Minecraft.getInstance().isLocalServer()) { MODEL.onLeave(); return; }
            MODEL.onJoin(ClientChannel.serverHasChannel(), System.currentTimeMillis());
        });
        // A proxy backend switch that keeps client mod state (client-reset "warm switch") suppresses LoggingIn/LoggingOut,
        // but it always creates a new LocalPlayer: treat a new local player object as a (re)join and ask the server again.
        MinecraftForge.EVENT_BUS.addListener((net.minecraftforge.event.entity.EntityJoinLevelEvent e) -> {
            if (!e.getLevel().isClientSide() || !(e.getEntity() instanceof net.minecraft.client.player.LocalPlayer)) return;
            if (Minecraft.getInstance().isLocalServer()) return;
            MODEL.onJoin(ClientChannel.serverHasChannel(), System.currentTimeMillis());
        });
        MinecraftForge.EVENT_BUS.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> MODEL.onLeave());
        AutoTest.init();
    }

    private static boolean send(String type, CompoundTag body) {
        try {
            return ClientChannel.send(Wire.encode(type, Wire.SCHEMA, body, Wire.MAX_C2S_BYTES));
        } catch (java.io.IOException e) {
            LOG.warn("[nestworld_inspector] cannot encode {}: {}", type, e.toString());
            return false;
        }
    }

    private static void onFrameBytes(byte[] data) {
        try {
            Wire.Frame f = Wire.decode(data, Wire.MAX_S2C_NBT);
            MODEL.onFrame(f.type(), f.schema(), f.body(), System.currentTimeMillis());
        } catch (java.io.IOException e) {
            LOG.debug("[nestworld_inspector] dropped malformed frame: {}", e.toString());
        }
    }

    private static void onClientTick(TickEvent.ClientTickEvent e) {
        if (e.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getInstance();
        long now = System.currentTimeMillis();
        MODEL.tick(now);
        while (OPEN.consumeClick()) {
            if (mc.screen == null) { MODEL.retryHello(System.currentTimeMillis()); mc.setScreen(new InspectorScreen()); }
        }
        while (OVERLAY.consumeClick()) {
            overlay = Overlay.values()[(overlay.ordinal() + 1) % Overlay.values().length];
            if (mc.player != null) {
                mc.player.displayClientMessage(Component.translatable("nestworld_inspector.overlay." + overlay.name().toLowerCase()), true);
            }
        }
        screenOpen = mc.screen instanceof InspectorScreen;
        Set<String> topics = new HashSet<>();
        if (screenOpen || overlay != Overlay.OFF) {
            topics.add("overview");
            topics.add("regions");
        }
        MODEL.ensureSubscribed(topics);
        if (overlay == Overlay.BLOCK_ENTITIES && now - lastNearMs > 2000 && MODEL.state() == InspectorModel.State.READY) {
            lastNearMs = now;
            MODEL.requestNear(4);
        }
        for (Views.Alert a; (a = MODEL.pollNewAlert()) != null; ) {
            SystemToast.add(mc.getToasts(), SystemToast.SystemToastIds.PERIODIC_NOTIFICATION,
                    Component.translatable("nestworld_inspector.alert.title"), alertText(a));
        }
        AutoTest.tick(mc, now);
    }

    static Component alertText(Views.Alert a) {
        return Component.translatableWithFallback("nestworld_inspector.alert." + a.key(), a.text(), a.args().toArray());
    }

    // ------------------------------------------------------------------ world overlay

    private static void onRender(RenderLevelStageEvent e) {
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS || overlay == Overlay.OFF) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null || mc.level == null || MODEL.state() != InspectorModel.State.READY) return;
        String dim = mc.level.dimension().location().toString();
        Views.DimRegions dr = null;
        for (Views.DimRegions d : MODEL.regions()) if (d.id().equals(dim)) dr = d;
        Vec3 cam = e.getCamera().getPosition();
        PoseStack ps = e.getPoseStack();
        ps.pushPose();
        ps.translate(-cam.x, -cam.y, -cam.z);
        MultiBufferSource.BufferSource buffers = mc.renderBuffers().bufferSource();
        VertexConsumer vc = buffers.getBuffer(RenderType.lines());
        double feet = Math.floor(mc.player.getY());
        int pcx = mc.player.chunkPosition().x, pcz = mc.player.chunkPosition().z, view = 8;
        if (dr != null) {
            for (Views.Region r : dr.regions()) {
                if (r.maxCX() < pcx - view || r.minCX() > pcx + view || r.maxCZ() < pcz - view || r.minCZ() > pcz + view) continue;
                // clip huge regions to the view square so lines stay near the player
                int x0 = Math.max(r.minCX(), pcx - view - 1), x1 = Math.min(r.maxCX(), pcx + view + 1);
                int z0 = Math.max(r.minCZ(), pcz - view - 1), z1 = Math.min(r.maxCZ(), pcz + view + 1);
                float[] c = rgb(GraphMath.loadColor(r.ms()));
                AABB box = new AABB(x0 << 4, feet - 8, z0 << 4, (x1 + 1) << 4, feet + 24, (z1 + 1) << 4).deflate(0.05);
                LevelRenderer.renderLineBox(ps, vc, box, c[0], c[1], c[2], 1f);
                int b = dr.band();
                if (b > 0 && r.maxCX() - r.minCX() >= 2 * b && r.maxCZ() - r.minCZ() >= 2 * b) {   // border band inner edge
                    AABB inner = new AABB((r.minCX() + b) << 4, feet - 0.98, (r.minCZ() + b) << 4, (r.maxCX() + 1 - b) << 4,
                            feet - 0.96, (r.maxCZ() + 1 - b) << 4);
                    float[] g = rgb(GraphMath.regionColor(r.id()));
                    LevelRenderer.renderLineBox(ps, vc, inner, g[0], g[1], g[2], 0.6f);
                }
            }
        }
        if (overlay == Overlay.BLOCK_ENTITIES) {
            Views.Near near = MODEL.near();
            if (near != null && near.dim().equals(dim)) {
                double maxSq = 16.0 * 16 * (near.r() + 1) * (near.r() + 1);
                for (Views.Be b : near.bes()) {
                    BlockPos p = BlockPos.of(b.pos());
                    if (p.distToCenterSqr(cam) > maxSq) continue;
                    float[] c = rgb(b.reason() == 7 ? 0xFFFF33FF : b.domain() == Views.NONE ? 0xFFFF2626 : GraphMath.regionColor(b.domain()));
                    LevelRenderer.renderLineBox(ps, vc, new AABB(p).inflate(0.004), c[0], c[1], c[2], 1f);
                    if (b.group() > 0) LevelRenderer.renderLineBox(ps, vc, new AABB(p).inflate(0.07), 1f, 1f, 0.2f, 0.9f);
                }
                double fy = feet + 0.02;
                for (int dx = -near.r(); dx <= near.r(); dx++) {
                    for (int dz = -near.r(); dz <= near.r(); dz++) {
                        int cx = near.cx() + dx, cz = near.cz() + dz;
                        if ((near.chunkFlags(cx, cz) & 1) == 0) continue;   // border band: BE work runs on MAIN
                        double ax = (cx << 4) + 0.2, az = (cz << 4) + 0.2, bx = (cx << 4) + 15.8, bz = (cz << 4) + 15.8;
                        line(ps, vc, ax, fy, az, bx, fy, bz);
                        line(ps, vc, ax, fy, bz, bx, fy, az);
                    }
                }
            }
        }
        buffers.endBatch(RenderType.lines());
        ps.popPose();
    }

    static float[] rgb(int argb) {
        return new float[] {((argb >> 16) & 255) / 255f, ((argb >> 8) & 255) / 255f, (argb & 255) / 255f};
    }

    private static void line(PoseStack ps, VertexConsumer vc, double ax, double ay, double az, double bx, double by, double bz) {
        Matrix4f m = ps.last().pose();
        Matrix3f n = ps.last().normal();
        float dx = (float) (bx - ax), dy = (float) (by - ay), dz = (float) (bz - az);
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len == 0) return;
        dx /= len; dy /= len; dz /= len;
        vc.vertex(m, (float) ax, (float) ay, (float) az).color(1f, 0.15f, 0.15f, 1f).normal(n, dx, dy, dz).endVertex();
        vc.vertex(m, (float) bx, (float) by, (float) bz).color(1f, 0.15f, 0.15f, 1f).normal(n, dx, dy, dz).endVertex();
    }

    // ------------------------------------------------------------------ HUD

    private static void renderHud(ForgeGui gui, GuiGraphics g, float partialTick, int width, int height) {
        Minecraft mc = Minecraft.getInstance();
        if (overlay == Overlay.OFF || mc.options.hideGui || mc.options.renderDebug || mc.player == null || mc.screen instanceof InspectorScreen) return;
        Font font = mc.font;
        long now = System.currentTimeMillis();
        java.util.List<Component> lines = new java.util.ArrayList<>();
        InspectorModel.State st = MODEL.state();
        if (st != InspectorModel.State.READY) {
            lines.add(stateText(st));
        } else {
            Views.Overview o = MODEL.overview();
            if (o != null) {
                lines.add(Component.translatable("nestworld_inspector.hud.line", Fmt.f1(o.tps()), Fmt.f1(o.mspt()),
                        Fmt.mb(o.heap().usedMb()), Fmt.mb(o.heap().maxMb()))
                        .append(MODEL.overviewAgeMs(now) > 3000 ? Component.translatable("nestworld_inspector.hud.stale") : Component.empty()));
            }
            String dim = mc.level == null ? "" : mc.level.dimension().location().toString();
            int cx = mc.player.chunkPosition().x, cz = mc.player.chunkPosition().z;
            Views.Region here = null;
            int band = 0;
            for (Views.DimRegions d : MODEL.regions()) if (d.id().equals(dim)) { here = d.at(cx, cz); band = d.band(); }
            if (here == null) {
                lines.add(Component.translatable("nestworld_inspector.hud.no_region"));
            } else {
                boolean inBand = cx < here.minCX() + band || cx > here.maxCX() - band || cz < here.minCZ() + band || cz > here.maxCZ() - band;
                lines.add(Component.translatable("nestworld_inspector.hud.region", here.id(), Fmt.f2(here.ms()),
                        Component.translatable(here.freeRunning() ? "nestworld_inspector.free" : "nestworld_inspector.barrier"),
                        Component.translatable(inBand ? "nestworld_inspector.hud.band" : "nestworld_inspector.hud.interior")));
            }
            if (overlay == Overlay.BLOCK_ENTITIES && mc.hitResult instanceof BlockHitResult bh && bh.getType() == HitResult.Type.BLOCK) {
                Views.Near near = MODEL.near();
                if (near != null) {
                    long key = bh.getBlockPos().asLong();
                    for (Views.Be b : near.bes()) {
                        if (b.pos() != key) continue;
                        lines.add(Component.literal(b.type() + " → ").append(b.domain() == Views.NONE ? Component.literal("MAIN")
                                : Component.literal("REGION#" + b.domain())).append(" ← ")
                                .append(Component.translatable("nestworld_inspector.reason." + Views.reasonKey(b.reason()))));
                    }
                }
            }
            lines.add(Component.translatable("nestworld_inspector.hud.legend." + overlay.name().toLowerCase()));
        }
        int y = 4;
        for (Component c : lines) {
            for (var seq : font.split(c, Math.max(80, width - 12))) {   // wrap long lines (legend) at narrow GUI scales
                g.fill(2, y - 1, 6 + font.width(seq), y + 9, 0x90000000);
                g.drawString(font, seq, 4, y, 0xFFFFFFFF, false);
                y += 10;
            }
        }
    }

    static Component stateText(InspectorModel.State st) {
        return switch (st) {
            case NO_PERMISSION -> Component.translatable("nestworld_inspector.state.no_permission", MODEL.op(), MODEL.needView());
            case INCOMPATIBLE -> Component.translatable("nestworld_inspector.state.incompatible", Wire.PROTOCOL_MIN, Wire.PROTOCOL,
                    MODEL.serverMin(), MODEL.serverMax());
            default -> Component.translatable("nestworld_inspector.state." + st.name().toLowerCase());
        };
    }
}
