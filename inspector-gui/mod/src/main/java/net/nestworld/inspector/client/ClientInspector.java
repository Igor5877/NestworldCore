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
import net.minecraft.world.level.ClipContext;
import net.minecraft.core.Direction;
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
import net.nestworld.inspector.gui.game.Panel;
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
    public static final KeyMapping OPEN = new KeyMapping("key.nestworld_inspector.open", InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_O, "key.categories.nestworld_inspector");
    public static final KeyMapping OVERLAY = new KeyMapping("key.nestworld_inspector.overlay", InputConstants.Type.KEYSYM,
            GLFW.GLFW_KEY_F7, "key.categories.nestworld_inspector");
    /** The screen from before the panel (gui/): machines around the player and the settings of the marks. No key by default. */
    static final KeyMapping NEARBY = new KeyMapping("key.nestworld_inspector.nearby", InputConstants.Type.KEYSYM,
            InputConstants.UNKNOWN.getValue(), "key.categories.nestworld_inspector");

    /** Overlay modes cycled by the overlay key: off → regions (load colour) → regions + block entities → off. */
    public enum Overlay { OFF, REGIONS, BLOCK_ENTITIES }

    public static final InspectorModel MODEL = new InspectorModel(ClientInspector::send);
    static Overlay overlay = Overlay.OFF;
    static boolean screenOpen;
    private static long lastNearMs;

    public static void init(IEventBus modBus) {
        ClientChannel.register(ClientInspector::onFrameBytes);
        modBus.addListener((RegisterKeyMappingsEvent e) -> { e.register(OPEN); e.register(OVERLAY); e.register(NEARBY); });
        modBus.addListener((RegisterGuiOverlaysEvent e) -> e.registerAboveAll("nwinspect_hud", ClientInspector::renderHud));
        MinecraftForge.EVENT_BUS.addListener(ClientInspector::onClientTick);
        MinecraftForge.EVENT_BUS.addListener(ClientInspector::onRender);
        MinecraftForge.EVENT_BUS.addListener((TickEvent.RenderTickEvent event) -> {
            if (event.phase == TickEvent.Phase.START) worldPass.reset();
        });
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
        Panel.init();
        AutoTest.init();
    }

    /** The machines around the player with the filters of the marks in the world; false while the server gives none. */
    public static boolean openMachines() {
        if (MODEL.state() != InspectorModel.State.READY) return false;
        InspectorScreen.tab = java.util.List.of(InspectorScreen.TABS).indexOf("machines");
        Minecraft.getInstance().setScreen(new InspectorScreen(Minecraft.getInstance().screen));      // Escape leads back to the panel
        return true;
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
            if (mc.screen == null) { MODEL.retryHello(System.currentTimeMillis()); Panel.open(); }
        }
        while (NEARBY.consumeClick()) {
            if (mc.screen == null) { MODEL.retryHello(System.currentTimeMillis()); mc.setScreen(new InspectorScreen()); }
        }
        while (OVERLAY.consumeClick()) {
            overlay = Overlay.values()[(overlay.ordinal() + 1) % Overlay.values().length];
            legendUntilMs = now + 8000;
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
        if (MODEL.watch) topics.add("overview");
        MODEL.ensureSubscribed(topics);
        boolean scanning = overlay == Overlay.BLOCK_ENTITIES || (mc.screen instanceof InspectorScreen && InspectorScreen.machinesOpen());
        Views.Near snapshot = MODEL.near();
        Machines.update(mc, scanning && MODEL.state() == InspectorModel.State.READY && mc.level != null && mc.player != null
                && snapshot != null && snapshot.dim().equals(mc.level.dimension().location().toString())
                && snapshot.r() == Machines.radius && MODEL.nearAgeMs(now) < 6000 ? snapshot : null);
        if (scanning && now - lastNearMs > 2000 && MODEL.state() == InspectorModel.State.READY) {
            lastNearMs = now;
            MODEL.requestNear(Machines.radius);
        }
        for (Views.Alert a; (a = MODEL.pollNewAlert()) != null; ) {
            SystemToast.add(mc.getToasts(), SystemToast.SystemToastIds.PERIODIC_NOTIFICATION,
                    Component.translatable(a.legacyGrowth() ? "nestworld_inspector.mem.notice" : "nestworld_inspector.alert.title"), alertText(a));
        }
        AutoTest.tick(mc, now);
    }

    static Component alertText(Views.Alert a) {
        return Component.translatableWithFallback("nestworld_inspector.alert." + a.key(), a.text(), a.args().toArray());
    }

    // ------------------------------------------------------------------ world overlay

    // Forge 47 passes the projection stack, not the world camera stack, at AFTER_LEVEL.
    // Capture the actual world pose but submit no geometry in intermediate shader passes.
    private static final OverlayPass<PoseStack> worldPass = new OverlayPass<>();
    private static final class Lines {
        static final MultiBufferSource.BufferSource BUFFER = MultiBufferSource.immediate(
                new com.mojang.blaze3d.vertex.BufferBuilder(65536));
    }

    private static void onRender(RenderLevelStageEvent e) {
        Minecraft mc = Minecraft.getInstance();
        if (overlay == Overlay.OFF || mc.options.hideGui || mc.player == null || mc.level == null
                || MODEL.state() != InspectorModel.State.READY) {
            worldPass.reset();
            return;
        }
        if (e.getCamera() != mc.gameRenderer.getMainCamera()) return;
        if (e.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            PoseStack copy = new PoseStack();
            copy.last().pose().set(e.getPoseStack().last().pose());
            copy.last().normal().set(e.getPoseStack().last().normal());
            worldPass.capture(copy);
            return;
        }
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        PoseStack ps = worldPass.take();
        if (ps == null) return;
        String dim = mc.level.dimension().location().toString();
        Views.DimRegions dr = null;
        for (Views.DimRegions d : MODEL.regions()) if (d.id().equals(dim)) dr = d;
        Vec3 cam = e.getCamera().getPosition();
        ps.translate(-cam.x, -cam.y, -cam.z);
        MultiBufferSource.BufferSource buffers = Lines.BUFFER;
        VertexConsumer vc = buffers.getBuffer(RenderType.lines());
        double feet = Math.floor(mc.player.getY());
        int pcx = mc.player.chunkPosition().x, pcz = mc.player.chunkPosition().z, view = 8;
        if (dr != null) {
            for (Views.Region r : dr.regions()) {
                if (r.maxCX() < pcx - view || r.minCX() > pcx + view || r.maxCZ() < pcz - view || r.minCZ() > pcz + view) continue;
                // Only REAL region edges are drawn (an edge that lies inside the view square). A region that fills the
                // whole view draws nothing: the old clipped box put lines where no boundary exists.
                int vx0 = pcx - view, vx1 = pcx + view, vz0 = pcz - view, vz1 = pcz + view;
                int x0 = Math.max(r.minCX(), vx0), x1 = Math.min(r.maxCX(), vx1);
                int z0 = Math.max(r.minCZ(), vz0), z1 = Math.min(r.maxCZ(), vz1);
                float[] c = rgb(GraphMath.loadColor(r.ms()));
                double bx0 = (x0 << 4), bx1 = ((x1 + 1) << 4), bz0 = (z0 << 4), bz1 = ((z1 + 1) << 4);
                if (r.minCX() >= vx0) fence(ps, vc, bx0 + 0.05, bz0, bx0 + 0.05, bz1, feet, c, 1f);
                if (r.maxCX() <= vx1) fence(ps, vc, bx1 - 0.05, bz0, bx1 - 0.05, bz1, feet, c, 1f);
                if (r.minCZ() >= vz0) fence(ps, vc, bx0, bz0 + 0.05, bx1, bz0 + 0.05, feet, c, 1f);
                if (r.maxCZ() <= vz1) fence(ps, vc, bx0, bz1 - 0.05, bx1, bz1 - 0.05, feet, c, 1f);
                int b = dr.band();
                if (b > 0 && r.maxCX() - r.minCX() >= 2 * b && r.maxCZ() - r.minCZ() >= 2 * b) {   // border band inner edge
                    float[] g = rgb(GraphMath.regionColor(r.id()));
                    double gy = feet + 0.03;
                    int ix0 = r.minCX() + b, ix1 = r.maxCX() - b, iz0 = r.minCZ() + b, iz1 = r.maxCZ() - b;
                    double cx0 = Math.max(ix0, vx0) << 4, cx1 = (Math.min(ix1, vx1) + 1) << 4;
                    double cz0 = Math.max(iz0, vz0) << 4, cz1 = (Math.min(iz1, vz1) + 1) << 4;
                    if (cx0 < cx1 && cz0 < cz1) {
                        if (ix0 >= vx0) cline(ps, vc, cx0, gy, cz0, cx0, gy, cz1, g, 0.6f);
                        if (ix1 <= vx1) cline(ps, vc, cx1, gy, cz0, cx1, gy, cz1, g, 0.6f);
                        if (iz0 >= vz0) cline(ps, vc, cx0, gy, cz0, cx1, gy, cz0, g, 0.6f);
                        if (iz1 <= vz1) cline(ps, vc, cx0, gy, cz1, cx1, gy, cz1, g, 0.6f);
                    }
                }
            }
        }
        if (overlay == Overlay.BLOCK_ENTITIES) {
            Views.Near near = Machines.source;
            if (near != null && near.dim().equals(dim)) {
                BlockPos target = mc.hitResult instanceof BlockHitResult hit && hit.getType() == HitResult.Type.BLOCK ? hit.getBlockPos() : null;
                var filtered = Machines.filtered();
                if (target != null && filtered.stream().anyMatch(b -> b.pos()==target.asLong())
                        && mc.level.hasChunkAt(target) && !mc.level.isEmptyBlock(target)) {
                    LevelRenderer.renderLineBox(ps,vc,new AABB(target).inflate(.01),1f,.86f,.32f,1f);
                }
                updateMarkers(mc,cam,filtered,e.getFrustum());
                for (Marker marker : markers) {
                    if (marker.pos().equals(target)) continue;
                    Vec3 q = marker.point();
                    float[] c = marker.tint();
                    double x=q.x, y=q.y, z=q.z;
                    double r=.085;
                    if (marker.axis()!=Direction.Axis.X) cline(ps,vc,x-r,y,z,x+r,y,z,c,.88f);
                    if (marker.axis()!=Direction.Axis.Y) cline(ps,vc,x,y-r,z,x,y+r,z,c,.88f);
                    if (marker.axis()!=Direction.Axis.Z) cline(ps,vc,x,y,z-r,x,y,z+r,c,.88f);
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
    }

    private record Marker(BlockPos pos, Vec3 point, Direction.Axis axis, float[] tint) {}
    private static final java.util.List<Marker> markers = new java.util.ArrayList<>();
    private static java.util.List<Views.Be> lastRows;
    private static Vec3 lastCamera;
    private static long nextCheck;

    // Bound ray work independently of the size of the server's "near" reply.
    private static void updateMarkers(Minecraft mc, Vec3 camera, java.util.List<Views.Be> rows, net.minecraft.client.renderer.culling.Frustum frustum) {
        long now = System.nanoTime();
        if (lastRows == rows && now < nextCheck && camera.distanceToSqr(lastCamera) < 1) return;
        lastRows = rows;
        lastCamera = camera;
        nextCheck = now + 150_000_000L;
        markers.clear();
        int range = MarkerRange.blocks(Machines.radius);
        var candidates = new java.util.ArrayList<Views.Be>();
        for (Views.Be b : rows) {
            BlockPos p = BlockPos.of(b.pos());
            if (p.distToCenterSqr(camera) > range*range || !mc.level.hasChunkAt(p)
                    || !frustum.isVisible(new AABB(p)) || mc.level.isEmptyBlock(p)) continue;
            candidates.add(b);
        }
        for (int i=0; i<Math.min(candidates.size(), MarkerRange.MAX_RAYS); i++) {
            Views.Be b = candidates.get(MarkerRange.sample(i,candidates.size()));
            BlockPos p = BlockPos.of(b.pos());
            BlockHitResult hit = mc.level.clip(new ClipContext(camera,Vec3.atCenterOf(p),
                    ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, mc.player));
            if (hit.getType()!=HitResult.Type.BLOCK || !p.equals(hit.getBlockPos()) || hit.isInside()) continue;
            Direction face = hit.getDirection();
            int color = Machines.unknown(b) ? 0xFFAAAAAA : b.reason()==7 ? 0xFFFF55DD
                    : b.domain()==Views.NONE ? 0xFF48AFFF : 0xFF53DB91;
            markers.add(new Marker(p,hit.getLocation().relative(face,.008),face.getAxis(),rgb(color)));
        }
    }

    static float[] rgb(int argb) {
        return new float[] {((argb >> 16) & 255) / 255f, ((argb >> 8) & 255) / 255f, (argb & 255) / 255f};
    }

    /** A region edge as a low fence along the ground: two rails (feet and +2 blocks) and a post every chunk. */
    private static void fence(PoseStack ps, VertexConsumer vc, double ax, double az, double bx, double bz, double feet, float[] c, float a) {
        cline(ps, vc, ax, feet + 0.05, az, bx, feet + 0.05, bz, c, a);
        cline(ps, vc, ax, feet + 2.0, az, bx, feet + 2.0, bz, c, a);
        double len = Math.max(Math.abs(bx - ax), Math.abs(bz - az));
        int posts = (int) Math.min(64, Math.floor(len / 16));
        for (int i = 0; i <= posts; i++) {
            double t = posts == 0 ? 0 : (double) i / posts;
            double px = ax + (bx - ax) * t, pz = az + (bz - az) * t;
            cline(ps, vc, px, feet + 0.05, pz, px, feet + 2.0, pz, c, a);
        }
    }

    private static void cline(PoseStack ps, VertexConsumer vc, double ax, double ay, double az, double bx, double by, double bz,
            float[] c, float a) {
        Matrix4f m = ps.last().pose();
        Matrix3f n = ps.last().normal();
        float dx = (float) (bx - ax), dy = (float) (by - ay), dz = (float) (bz - az);
        float len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len == 0) return;
        dx /= len; dy /= len; dz /= len;
        vc.vertex(m, (float) ax, (float) ay, (float) az).color(c[0], c[1], c[2], a).normal(n, dx, dy, dz).endVertex();
        vc.vertex(m, (float) bx, (float) by, (float) bz).color(c[0], c[1], c[2], a).normal(n, dx, dy, dz).endVertex();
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

    private static long legendUntilMs;

    static String health(InspectorModel m,long now) {
        if (m.state()!=InspectorModel.State.READY) return stateText(m.state()).getString();
        if (m.silence(now)>3500) return InspectorScreen.tr("ui.silent")+" "+m.silence(now)/1000+" s";
        if (m.overview()==null) return InspectorScreen.tr("ui.noSample");
        if (m.zeroAge(now)>=3000) return InspectorScreen.tr("ui.stopped")+" "+m.zeroAge(now)/1000+" s";
        var o=m.overview();
        return InspectorScreen.tr(o.tps()<18?"ui.slow":"ui.live")+"  ·  "+Fmt.f1(o.tps())+" TPS   "+Fmt.f1(o.mspt())+" ms";
    }

    private static void renderHud(ForgeGui gui, GuiGraphics g, float partialTick, int width, int height) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.options.hideGui || mc.options.renderDebug || mc.player == null || mc.screen instanceof InspectorScreen || Panel.shown()) return;
        if (overlay==Overlay.OFF) {
            if(MODEL.watch && MODEL.interrupted(System.currentTimeMillis())) {
                String message=health(MODEL,System.currentTimeMillis());
                g.fill(4,68,Math.min(width-4,mc.font.width(message)+17),85,0xEE38171B);
                g.drawString(mc.font,message,9,72,0xFFFF9999,false);
            }
            return;
        }
        Font font = mc.font;
        long now = System.currentTimeMillis();
        java.util.List<Component> lines = new java.util.ArrayList<>();
        InspectorModel.State st = MODEL.state();
        if (st != InspectorModel.State.READY) {
            lines.add(stateText(st));
        } else {
            if (MODEL.interrupted(now)) lines.add(Component.literal(health(MODEL,now)).withStyle(net.minecraft.ChatFormatting.RED));
            Views.Overview o = MODEL.overview();
            if (o != null) {
                lines.add(Component.translatable("nestworld_inspector.hud.line", Fmt.f1(o.tps()), Fmt.f1(o.mspt()),
                        Fmt.memory(o.heap().usedMb(), -1), Fmt.memory(o.heap().maxMb(), -1))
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
            if (overlay == Overlay.BLOCK_ENTITIES && Machines.source != null) {
                lines.add(Component.literal("F7  " + Component.translatable("nestworld_inspector.machines.range",MarkerRange.blocks(Machines.radius)).getString() + "   " + Machines.filtered().size() + "/" + Machines.rows.size()
                        + "   " + InspectorScreen.tr("machines." + Machines.FILTERS[Machines.filter]) + "  " + Machines.query));
                if (Machines.source.truncated()) lines.add(Component.translatable("nestworld_inspector.machines.partial").withStyle(net.minecraft.ChatFormatting.GOLD));
            }
            if (overlay == Overlay.BLOCK_ENTITIES && mc.hitResult instanceof BlockHitResult bh && bh.getType() == HitResult.Type.BLOCK) {
                Views.Near near = Machines.source;
                if (near != null && near.dim().equals(dim)) {
                    long key = bh.getBlockPos().asLong();
                    for (Views.Be b : Machines.rows) {
                        if (b.pos() != key) continue;
                        lines.add(Component.literal(b.type() + " → ").append(Component.literal(Machines.domain(b))).append(" ← ")
                                .append(Component.translatable("nestworld_inspector.reason." + Views.reasonKey(b.reason()))));
                    }
                }
            }
            if (now < legendUntilMs) lines.add(Component.translatable("nestworld_inspector.hud.legend." + overlay.name().toLowerCase()));
        }
        // Reserve top centre for the targeted block tooltip. Keep the crosshair clear.
        int x = 9, y = Math.max(70, Math.min(130, height / 5));
        float scale = Math.min(1f, Math.max(.55f, (width / 2f - 20) / 290f));
        int wrap = Math.max(100, Math.min(320, (int)((width / 2f - 20) / scale)));
        var rendered = new java.util.ArrayList<net.minecraft.util.FormattedCharSequence>();
        for (Component c : lines) rendered.addAll(font.split(c, wrap));
        int panelW = rendered.stream().mapToInt(font::width).max().orElse(0);
        int panelH = rendered.size() * 11;
        scale = Math.min(scale, Math.max(1, height-y-28)/(float)Math.max(1,panelH+6));
        g.pose().pushPose();
        try {
            g.pose().translate(x, y, 0);
            g.pose().scale(scale, scale, 1);
            g.fill(-5,-4,panelW+5,panelH+2,0xCF091321);
            g.fill(-5,-4,-3,panelH+2,0xFF72BCFF);
            int row=0;
            for (var seq : rendered) {
                g.drawString(font,seq,0,row,0xFFFFFFFF,false);
                row+=11;
            }
        } finally { g.pose().popPose(); }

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
