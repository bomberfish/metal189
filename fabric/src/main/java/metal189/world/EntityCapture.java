package metal189.world;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import metal189.backend.Mtl;
import metal189.backend.MtlTextureView;
import metal189.config.Config;
import metal189.engine.Eng;
import metal189.mixin.RenderTypeAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.model.Model;
import net.minecraft.client.renderer.OrderedSubmitNodeCollector;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.block.MovingBlockRenderState;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.feature.ModelFeatureRenderer;
import net.minecraft.client.renderer.gizmos.DrawableGizmoPrimitives;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.QuadParticleRenderState;
import net.minecraft.client.renderer.texture.UvMapping;
import net.minecraft.client.resources.model.geometry.ItemQuads;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;

/**
 * Mobs in water drawn by the engine (Mobs in Water). Minecraft draws entities after the engine's
 * world, so a fish under the surface would sit on top of the water, lit flat. Here each entity in
 * water is submitted (as Minecraft's own submit would) into a capture before the engine renders:
 * its solid and cutout model layers become engine geometry (Geometry), lit, shadowed and seen
 * through the water like the sea floor. Minecraft's own submission then goes through a collector
 * that drops just those layers (EntitySubmitMixin), so name tags, shadows and translucent layers
 * stay as they were.
 */
public final class EntityCapture {
    private EntityCapture() {}

    private static final Set<EntityRenderState> CAPTURED = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Map<RenderType, Kind> KINDS = new IdentityHashMap<>();
    private static final Map<Identifier, Integer> TEXTURE_IDS = new HashMap<>();
    private static final Map<Integer, Identifier> USED = new HashMap<>();
    private static final Sink SINK = new Sink();
    private static final Capture CAPTURE = new Capture();
    private static int nextTexture = 0x50000000;   // engine texture ids of entity textures
    private static boolean warned;
    private static final boolean ALL = Boolean.getBoolean("metal189.captureAllEntities");   // tests: every entity

    /** An entity layer the engine draws: its engine texture, flags (1 alpha-tested); flags -1: Minecraft's. */
    private record Kind(int tex, int flags, Identifier location) {}
    private static final Kind NONE = new Kind(0, -1, null);

    /** Start of LevelRenderer.submitEntities. */
    public static void beginFrame() {
        CAPTURED.clear();
        Geometry.begin();
        USED.clear();
    }

    /**
     * An entity Minecraft is about to submit: captured for the engine if it is in water; then
     * Minecraft's submission is to drop the captured layers (without).
     */
    public static boolean capture(EntityRenderDispatcher d, EntityRenderState s, CameraRenderState cam, double x, double y, double z, PoseStack ps) {
        if (!Config.waterMobsInEngine || !Pipeline.advanced() || s.isInvisible) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null) return false;
        BlockPos at = BlockPos.containing(s.x, s.y + Math.min(0.25, s.boundingBoxHeight * 0.5), s.z);
        if (!ALL && !mc.level.getFluidState(at).is(FluidTags.WATER)) return false;
        SINK.begin();
        try {
            d.submit(s, cam, x, y, z, ps, CAPTURE);
        } catch (Throwable t) {
            SINK.discard();
            if (!warned) {
                warned = true;
                Mtl.LOG.warn("metal189: capturing an entity failed (left to Minecraft)", t);
            }
            return false;
        }
        if (!SINK.end()) return false;
        CAPTURED.add(s);
        return true;
    }

    /** Minecraft's collector for a captured entity: the engine's layers dropped, everything else passed on. */
    public static SubmitNodeCollector without(SubmitNodeCollector c) { return new Filter(c); }

    /** Before the engine renders: the textures used and the geometry, to the engine. */
    public static void submit() {
        Minecraft mc = Minecraft.getInstance();
        for (Map.Entry<Integer, Identifier> e : USED.entrySet()) {
            try {
                MtlTextureView v = (MtlTextureView) mc.getTextureManager().getTexture(e.getValue()).getTextureView();
                Eng.texture(e.getKey(), v.texture().handle());   // (again each frame: a reload replaces textures)
            } catch (Throwable t) {
                // not loaded (capture loads it): not drawn this frame
            }
        }
        Geometry.submit();
    }

    // a render type's description names its texture: "TextureBinding[location=ns:path, sampler=..."
    private static final Pattern LOCATION = Pattern.compile("location=([a-z0-9_.\\-]+:[a-z0-9_./\\-]+)");

    private static Kind kind(RenderType rt) {
        Kind k = KINDS.get(rt);
        if (k != null) return k;
        k = NONE;
        try {
            String name = ((RenderTypeAccessor) rt).metal189$name();
            boolean ok = !name.contains("glint") && !name.contains("translucent") && !name.contains("emissive")
                && (name.startsWith("entity_solid") || name.startsWith("entity_cutout") || name.startsWith("entity_smooth_cutout")
                    || name.equals("armor_cutout_no_cull"));
            if (ok) {
                Matcher m = LOCATION.matcher(rt.toString());
                Identifier tex = m.find() ? Identifier.tryParse(m.group(1)) : null;
                if (tex != null) {
                    int id = TEXTURE_IDS.computeIfAbsent(tex, t -> nextTexture++);
                    k = new Kind(id, name.contains("cutout") ? 1 : 0, tex);
                }
            }
        } catch (Throwable t) {
            k = NONE;
        }
        KINDS.put(rt, k);
        return k;
    }

    private static boolean ours(RenderType rt) { return kind(rt).flags >= 0; }

    // ---- the capture: model layers into vertex lists ----

    /** Captures one entity's layers: a vertex list per layer, appended to Geometry at its end. */
    private static final class Sink {
        private final Map<RenderType, Layer> layers = new LinkedHashMap<>();

        void begin() { for (Layer l : this.layers.values()) l.n = 0; }

        void discard() { begin(); }

        VertexConsumer layer(RenderType rt) { return this.layers.computeIfAbsent(rt, r -> new Layer()); }

        boolean end() {
            boolean any = false;
            for (Map.Entry<RenderType, Layer> e : this.layers.entrySet()) {
                Layer l = e.getValue();
                l.finish();
                int count = (l.n / 4) * 4;
                if (count == 0) continue;
                Kind k = kind(e.getKey());
                int first = Geometry.vertices();
                long a = Geometry.reserve(count);
                float[] f = l.v;
                for (int i = 0; i < count; i++) {
                    int o = i * Layer.W;
                    Geometry.put(a + (long) i * Geometry.STRIDE, f[o], f[o + 1], f[o + 2], Float.floatToRawIntBits(f[o + 3]), f[o + 4], f[o + 5],
                        (int) f[o + 6], (int) f[o + 7], f[o + 8], f[o + 9], f[o + 10]);
                }
                Geometry.advance(count);
                Geometry.addDraw(first, count, k.tex, k.flags);
                if (!USED.containsKey(k.tex)) {
                    // loaded now if Minecraft has not yet (it may never draw this entity itself): the
                    // engine's hook runs inside a render pass, where textures cannot be uploaded
                    Minecraft.getInstance().getTextureManager().getTexture(k.location);
                    USED.put(k.tex, k.location);
                }
                any = true;
            }
            return any;
        }
    }

    /** One layer's vertices: position, colour (bits), uv, block and sky light, normal. */
    private static final class Layer implements VertexConsumer {
        static final int W = 11;
        float[] v = new float[W * 256];
        int n;
        boolean open;
        int r, g, b, a, overlayV = 10, block, sky;
        float x, y, z, u, vv, nx, ny = 1, nz;

        void finish() {
            if (!this.open) return;
            this.open = false;
            if ((this.n + 1) * W > this.v.length) this.v = java.util.Arrays.copyOf(this.v, this.v.length * 2);
            int gg = this.g, bb = this.b;
            if (this.overlayV < 8) {   // hurt: Minecraft's red overlay
                gg = gg * 6 / 10;
                bb = bb * 6 / 10;
            }
            int o = this.n++ * W;
            this.v[o] = this.x;
            this.v[o + 1] = this.y;
            this.v[o + 2] = this.z;
            this.v[o + 3] = Float.intBitsToFloat((Math.min(255, this.a) << 24) | (Math.min(255, bb) << 16) | (Math.min(255, gg) << 8) | Math.min(255, this.r));
            this.v[o + 4] = this.u;
            this.v[o + 5] = this.vv;
            this.v[o + 6] = this.block;
            this.v[o + 7] = this.sky;
            this.v[o + 8] = this.nx;
            this.v[o + 9] = this.ny;
            this.v[o + 10] = this.nz;
        }

        @Override
        public VertexConsumer addVertex(float x, float y, float z) {
            finish();
            this.open = true;
            this.x = x;
            this.y = y;
            this.z = z;
            this.r = this.g = this.b = this.a = 255;
            this.overlayV = 10;
            return this;
        }

        @Override
        public VertexConsumer setColor(int r, int g, int b, int a) {
            this.r = r;
            this.g = g;
            this.b = b;
            this.a = a;
            return this;
        }

        @Override
        public VertexConsumer setColor(int argb) {
            return setColor((argb >> 16) & 255, (argb >> 8) & 255, argb & 255, argb >>> 24);
        }

        @Override
        public VertexConsumer setUv(float u, float v) {
            this.u = u;
            this.vv = v;
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) {
            this.overlayV = v;
            return this;
        }

        @Override
        public VertexConsumer setUv2(int u, int v) {
            this.block = u;
            this.sky = v;
            return this;
        }

        @Override
        public VertexConsumer setNormal(float x, float y, float z) {
            this.nx = x;
            this.ny = y;
            this.nz = z;
            return this;
        }

        @Override
        public VertexConsumer setLineWidth(float w) { return this; }

        @Override
        public VertexConsumer setUv3(float u, float v) { return this; }
    }

    /** The collector an entity is submitted to for the engine: its models' engine layers drawn into the sink. */
    private static final class Capture implements SubmitNodeCollector {
        @Override
        public OrderedSubmitNodeCollector order(int order) { return this; }

        @Override
        public <S> void submitModel(Model<? super S> model, S state, PoseStack ps, RenderType rt, int light, int overlay, int color, UvMapping uv, int outline) {
            if (!ours(rt)) return;
            VertexConsumer vc = SINK.layer(rt);
            if (uv != null) vc = uv.wrap(vc);
            model.setupAnim(state);
            model.renderToBuffer(ps, vc, light, overlay, color);
        }

        @Override
        public void submitCustomGeometry(PoseStack ps, RenderType rt, CustomGeometryRenderer r) {
            if (ours(rt)) r.render(ps.last(), SINK.layer(rt));
        }

        @Override public void submitShadow(PoseStack ps, float r, List<EntityRenderState.ShadowPiece> p) {}
        @Override public void submitNameTag(PoseStack ps, Vec3 v, int i, Component c, boolean b, int j, CameraRenderState cam) {}
        @Override public void submitText(PoseStack ps, float x, float y, FormattedCharSequence t, boolean s, Font.DisplayMode m, int a, int b, int c, int d) {}
        @Override public void submitTextBackground(PoseStack ps, float x0, float y0, float x1, float y1, int c, Font.DisplayMode m, int l) {}
        @Override public void submitFlame(PoseStack ps, EntityRenderState s, Quaternionf q) {}
        @Override public void submitLeash(PoseStack ps, EntityRenderState.LeashState l) {}
        @Override public <S> void submitCrumblingOverlay(Model<? super S> m, S s, PoseStack ps, RenderType rt, int a, int b, int c, ModelFeatureRenderer.CrumblingOverlay o) {}
        @Override public void submitMovingBlock(PoseStack ps, MovingBlockRenderState s, int l) {}
        @Override public void submitBlockModel(PoseStack ps, RenderType rt, List<BlockStateModelPart> parts, int[] tints, int a, int b, int c) {}
        @Override public void submitBreakingBlockModel(PoseStack ps, List<BlockStateModelPart> parts, int p, boolean b) {}
        @Override public void submitShapeOutline(PoseStack ps, VoxelShape s, RenderType rt, int c, float w, boolean b) {}
        @Override public void submitItem(PoseStack ps, ItemDisplayContext ctx, int a, int b, int c, int[] tints, ItemQuads q, ItemStackRenderState.FoilType f) {}
        @Override public void submitQuadParticleGroup(QuadParticleRenderState s) {}
        @Override public void submitGizmoPrimitives(DrawableGizmoPrimitives.Group g, CameraRenderState cam, boolean b) {}
    }

    /** Minecraft's collector for an entity the engine draws: the engine's layers dropped, everything else passed on. */
    private static class OrderedFilter implements OrderedSubmitNodeCollector {
        final OrderedSubmitNodeCollector d;

        OrderedFilter(OrderedSubmitNodeCollector d) { this.d = d; }

        @Override
        public <S> void submitModel(Model<? super S> model, S state, PoseStack ps, RenderType rt, int light, int overlay, int color, UvMapping uv, int outline) {
            if (!ours(rt)) this.d.submitModel(model, state, ps, rt, light, overlay, color, uv, outline);
        }

        @Override
        public void submitCustomGeometry(PoseStack ps, RenderType rt, SubmitNodeCollector.CustomGeometryRenderer r) {
            if (!ours(rt)) this.d.submitCustomGeometry(ps, rt, r);
        }

        @Override public void submitShadow(PoseStack ps, float r, List<EntityRenderState.ShadowPiece> p) { this.d.submitShadow(ps, r, p); }
        @Override public void submitNameTag(PoseStack ps, Vec3 v, int i, Component c, boolean b, int j, CameraRenderState cam) { this.d.submitNameTag(ps, v, i, c, b, j, cam); }
        @Override public void submitText(PoseStack ps, float x, float y, FormattedCharSequence t, boolean s, Font.DisplayMode m, int a, int b, int c, int e) { this.d.submitText(ps, x, y, t, s, m, a, b, c, e); }
        @Override public void submitTextBackground(PoseStack ps, float x0, float y0, float x1, float y1, int c, Font.DisplayMode m, int l) { this.d.submitTextBackground(ps, x0, y0, x1, y1, c, m, l); }
        @Override public void submitFlame(PoseStack ps, EntityRenderState s, Quaternionf q) { this.d.submitFlame(ps, s, q); }
        @Override public void submitLeash(PoseStack ps, EntityRenderState.LeashState l) { this.d.submitLeash(ps, l); }
        @Override public <S> void submitCrumblingOverlay(Model<? super S> m, S s, PoseStack ps, RenderType rt, int a, int b, int c, ModelFeatureRenderer.CrumblingOverlay o) { this.d.submitCrumblingOverlay(m, s, ps, rt, a, b, c, o); }
        @Override public void submitMovingBlock(PoseStack ps, MovingBlockRenderState s, int l) { this.d.submitMovingBlock(ps, s, l); }
        @Override public void submitBlockModel(PoseStack ps, RenderType rt, List<BlockStateModelPart> parts, int[] tints, int a, int b, int c) { this.d.submitBlockModel(ps, rt, parts, tints, a, b, c); }
        @Override public void submitBreakingBlockModel(PoseStack ps, List<BlockStateModelPart> parts, int p, boolean b) { this.d.submitBreakingBlockModel(ps, parts, p, b); }
        @Override public void submitShapeOutline(PoseStack ps, VoxelShape s, RenderType rt, int c, float w, boolean b) { this.d.submitShapeOutline(ps, s, rt, c, w, b); }
        @Override public void submitItem(PoseStack ps, ItemDisplayContext ctx, int a, int b, int c, int[] tints, ItemQuads q, ItemStackRenderState.FoilType f) { this.d.submitItem(ps, ctx, a, b, c, tints, q, f); }
        @Override public void submitQuadParticleGroup(QuadParticleRenderState s) { this.d.submitQuadParticleGroup(s); }
        @Override public void submitGizmoPrimitives(DrawableGizmoPrimitives.Group g, CameraRenderState cam, boolean b) { this.d.submitGizmoPrimitives(g, cam, b); }
    }

    private static final class Filter extends OrderedFilter implements SubmitNodeCollector {
        Filter(SubmitNodeCollector d) { super(d); }

        @Override
        public OrderedSubmitNodeCollector order(int order) { return new OrderedFilter(((SubmitNodeCollector) this.d).order(order)); }
    }
}
