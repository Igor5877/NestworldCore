package net.nestworld.inspector.gui.game;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.List;
import java.util.OptionalDouble;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.api.distmarker.OnlyIn;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.nestworld.inspector.client.OverlayPass;
import net.nestworld.inspector.sdk.world.WorldObject;
import org.lwjgl.opengl.GL11;

/**
 * Shows in the world which blocks one object consists of: the outline of all of them together, faint where a wall is in
 * front, and a line upwards to find it from afar. Stays until it is switched off or the player leaves the server.
 */
@OnlyIn(Dist.CLIENT)
final class WorldMark {
    private static final int MOST = 2048;
    private static final float R = 1f, G = .86f, B = .32f;

    /** An edge from (x, y, z) along one axis. */
    record Edge(double x, double y, double z, double x2, double y2, double z2) {}

    private final OverlayPass<PoseStack> pass = new OverlayPass<>();
    private WorldObject shown;
    private List<Edge> edges = List.of();
    private Edge beam;
    private Object login;

    boolean shows(WorldObject o) { return shown != null && shown.ref().equals(o.ref()); }

    void toggle(WorldObject o) {
        if (shows(o)) { clear(); return; }
        shown = o;
        edges = new ArrayList<>(outline(o.blocks().size() > MOST ? o.blocks().subList(0, MOST) : o.blocks()));
        if (o.blocks().isEmpty() || o.truncated()) for (int[] b : o.boxes()) box(b, edges);
        double x0 = 1e9, z0 = 1e9, x1 = -1e9, y1 = -1e9, z1 = -1e9;
        for (Edge e : edges) {
            x0 = Math.min(x0, e.x);
            z0 = Math.min(z0, e.z);
            x1 = Math.max(x1, e.x2);
            y1 = Math.max(y1, e.y2);
            z1 = Math.max(z1, e.z2);
        }
        beam = edges.isEmpty() ? null : new Edge((x0 + x1) / 2, y1, (z0 + z1) / 2, (x0 + x1) / 2, y1 + 48, (z0 + z1) / 2);
        login = Minecraft.getInstance().level == null ? null : Minecraft.getInstance().level.registryAccess();
    }

    /** The middle of what is outlined, {x, z}; null when nothing is. */
    double[] centre() { return beam == null ? null : new double[] {beam.x, beam.z}; }

    void clear() {
        shown = null;
        edges = List.of();
        beam = null;
    }

    /** The edges of all blocks together, without the lines between blocks that touch. */
    static List<Edge> outline(List<int[]> blocks) {
        LongOpenHashSet all = new LongOpenHashSet();
        for (int[] b : blocks) if (b.length >= 3) all.add(BlockPos.asLong(b[0], b[1], b[2]));
        List<Edge> out = new ArrayList<>();
        for (long pos : all) {
            int x = BlockPos.getX(pos), y = BlockPos.getY(pos), z = BlockPos.getZ(pos);
            for (int axis = 0; axis < 3; axis++) for (int a = 0; a < 2; a++) for (int b = 0; b < 2; b++) {
                // the four blocks around this edge: (-1 or 0) steps across it in both directions
                boolean[] in = new boolean[4];
                int n = 0, first = -1;
                for (int i = 0; i < 4; i++) {
                    int da = a - 1 + (i & 1), db = b - 1 + (i >> 1);
                    in[i] = all.contains(axis == 0 ? BlockPos.asLong(x, y + da, z + db) : axis == 1 ? BlockPos.asLong(x + da, y, z + db) : BlockPos.asLong(x + da, y + db, z));
                    if (in[i]) { n++; if (first < 0) first = i; }
                }
                int me = (1 - a) | (1 - b) << 1;
                if (first != me || n == 4 || n == 2 && in[0] != in[3]) continue;          // seen from another block, inside, or in one plane
                double ex = x + (axis == 0 ? 0 : a), ey = y + (axis == 1 ? 0 : axis == 0 ? a : b), ez = z + (axis == 2 ? 0 : b);
                out.add(new Edge(ex, ey, ez, ex + (axis == 0 ? 1 : 0), ey + (axis == 1 ? 1 : 0), ez + (axis == 2 ? 1 : 0)));
            }
        }
        return out;
    }

    /** The twelve edges of a box given by its first and last block. */
    private static void box(int[] b, List<Edge> out) {
        if (b.length < 6) return;
        double x0 = b[0], y0 = b[1], z0 = b[2], x1 = b[3] + 1, y1 = b[4] + 1, z1 = b[5] + 1;
        for (int i = 0; i < 4; i++) {
            double y = (i & 1) == 0 ? y0 : y1, z = i < 2 ? z0 : z1, x = (i & 1) == 0 ? x0 : x1;
            out.add(new Edge(x0, y, z, x1, y, z));
            out.add(new Edge(x, y0, z, x, y1, z));
            out.add(new Edge(x, i < 2 ? y0 : y1, z0, x, i < 2 ? y0 : y1, z1));
        }
    }

    // ------------------------------------------------------------------ drawing

    /** Lines that are visible through walls. */
    private static final class Lines extends RenderType {
        private Lines() { super("", DefaultVertexFormat.POSITION, VertexFormat.Mode.LINES, 0, false, false, () -> {}, () -> {}); }

        static final RenderType THROUGH = RenderType.create("nestworld_inspector_mark", DefaultVertexFormat.POSITION_COLOR_NORMAL, VertexFormat.Mode.LINES, 256, false, false,
                RenderType.CompositeState.builder().setShaderState(RENDERTYPE_LINES_SHADER).setLineState(new LineStateShard(OptionalDouble.empty()))
                        .setLayeringState(VIEW_OFFSET_Z_LAYERING).setTransparencyState(TRANSLUCENT_TRANSPARENCY).setDepthTestState(NO_DEPTH_TEST)
                        .setWriteMaskState(COLOR_WRITE).setCullState(NO_CULL).createCompositeState(false));
        static final MultiBufferSource.BufferSource BUFFER = MultiBufferSource.immediate(new BufferBuilder(65536));
    }

    void newFrame() { pass.reset(); }

    /**
     * At the end of the world Forge 47 hands over the projection and not the camera, so the camera's pose is taken a
     * step earlier, and the lines are drawn last, on top of what a shader pack has done.
     */
    void render(RenderLevelStageEvent e) {
        if (shown == null) return;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || mc.level.registryAccess() != login) { clear(); return; }
        if (mc.options.hideGui || e.getCamera() != mc.gameRenderer.getMainCamera() || !mc.level.dimension().location().toString().equals(shown.dimension())) return;
        if (e.getStage() == RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) {
            PoseStack p = new PoseStack();
            p.last().pose().set(e.getPoseStack().last().pose());
            p.last().normal().set(e.getPoseStack().last().normal());
            pass.capture(p);
            return;
        }
        if (e.getStage() != RenderLevelStageEvent.Stage.AFTER_LEVEL) return;
        PoseStack p = pass.take();
        if (p == null) return;
        Vec3 eye = e.getCamera().getPosition();
        boolean depth = GL11.glIsEnabled(GL11.GL_DEPTH_TEST);
        RenderSystem.disableDepthTest();                       // NO_DEPTH_TEST only leaves the test as it finds it, and here it is on
        lines(p, Lines.BUFFER.getBuffer(Lines.THROUGH), eye, .45f);
        Lines.BUFFER.endBatch(Lines.THROUGH);
        lines(p, Lines.BUFFER.getBuffer(RenderType.lines()), eye, 1f);
        Lines.BUFFER.endBatch(RenderType.lines());
        if (depth) RenderSystem.enableDepthTest(); else RenderSystem.disableDepthTest();
    }

    private void lines(PoseStack p, VertexConsumer v, Vec3 eye, float alpha) {
        for (Edge e : edges) line(p, v, eye, e, alpha, alpha);
        if (beam != null) line(p, v, eye, beam, alpha, 0);
    }

    private static void line(PoseStack p, VertexConsumer v, Vec3 eye, Edge e, float from, float to) {
        float dx = (float) (e.x2 - e.x), dy = (float) (e.y2 - e.y), dz = (float) (e.z2 - e.z), len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len == 0) return;
        v.vertex(p.last().pose(), (float) (e.x - eye.x), (float) (e.y - eye.y), (float) (e.z - eye.z)).color(R, G, B, from)
                .normal(p.last().normal(), dx / len, dy / len, dz / len).endVertex();
        v.vertex(p.last().pose(), (float) (e.x2 - eye.x), (float) (e.y2 - eye.y), (float) (e.z2 - eye.z)).color(R, G, B, to)
                .normal(p.last().normal(), dx / len, dy / len, dz / len).endVertex();
    }
}
