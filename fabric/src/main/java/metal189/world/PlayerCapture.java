package metal189.world;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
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
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;

/**
 * Your own player in first person, for the engine only (Player Shadow, 26.3). Minecraft does not
 * draw the camera's entity in first person, so the sun's shadow map and the ray-traced world would
 * have no player in them. Here it is submitted (as Minecraft would in third person) into a
 * capture, and its solid and cutout layers become shadow-only engine geometry (Geometry, flag 4):
 * it casts a shadow and shows in ray-traced reflections, AO and GI, but is never drawn in view.
 */
public final class PlayerCapture {
    private PlayerCapture() {}

    private static final Map<RenderType, Kind> KINDS = new IdentityHashMap<>();
    private static final Map<Identifier, Integer> TEXTURE_IDS = new HashMap<>();
    private static final Map<Integer, Identifier> USED = new HashMap<>();
    private static final Sink SINK = new Sink();
    private static final Capture CAPTURE = new Capture();
    private static int nextTexture = 0x50000000;   // engine texture ids of captured textures
    private static boolean warned;

    /** An entity layer the engine takes: its engine texture, flags (1 alpha-tested); flags -1: not. */
    private record Kind(int tex, int flags, Identifier location) {}
    private static final Kind NONE = new Kind(0, -1, null);

    /** Start of LevelRenderer.submitEntities: the first-person player, captured. */
    public static void capture(EntityRenderDispatcher d, CameraRenderState cam, PoseStack ps) {
        Geometry.begin();
        USED.clear();
        Minecraft mc = Minecraft.getInstance();
        if (!Config.playerShadow || !Pipeline.advanced() || mc.level == null || cam == null || !cam.isFirstPerson) return;
        Entity e = mc.getCameraEntity();
        if (e == null || e.isInvisible()) return;
        SINK.begin();
        try {
            EntityRenderState s = d.extractEntity(e, cam.cameraEntityPartialTicks);
            d.submit(s, cam, s.x - cam.pos.x, s.y - cam.pos.y, s.z - cam.pos.z, ps, CAPTURE);
        } catch (Throwable t) {
            SINK.discard();
            if (!warned) {
                warned = true;
                Mtl.LOG.warn("metal189: capturing the first-person player failed", t);
            }
            return;
        }
        SINK.end();
    }

    /** Before the engine renders: the textures used and the geometry, to the engine (then cleared for the next frame). */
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
        Geometry.begin();
        USED.clear();
    }

    // a render type's description names its texture: "TextureBinding[location=ns:path, sampler=..."
    private static final Pattern LOCATION = Pattern.compile("location=([a-z0-9_.\\-]+:[a-z0-9_./\\-]+)");

    private static Kind kind(RenderType rt) {
        Kind k = KINDS.get(rt);
        if (k != null) return k;
        k = NONE;
        try {
            String name = ((RenderTypeAccessor) rt).metal189$name();
            // players are drawn entity_translucent (skin layers with holes): alpha-tested here (skins are
            // opaque or clear, and this is for shadows and reflections only)
            boolean glint = name.equals("armor_cutout_no_cull_glint");   // enchanted armor: its glint in reflections
            boolean ok = glint || !name.contains("glint") && !name.contains("emissive")
                && (name.startsWith("entity_solid") || name.startsWith("entity_cutout") || name.startsWith("entity_smooth_cutout")
                    || name.equals("entity_translucent") || name.equals("armor_cutout_no_cull") || name.equals("armor_translucent"));
            if (ok) {
                Matcher m = LOCATION.matcher(rt.toString());
                Identifier tex = m.find() ? Identifier.tryParse(m.group(1)) : null;
                if (tex != null) {
                    int id = TEXTURE_IDS.computeIfAbsent(tex, t -> nextTexture++);
                    k = new Kind(id, (name.startsWith("entity_solid") ? 0 : 1) | (glint ? 16 : 0), tex);
                }
            }
        } catch (Throwable t) {
            k = NONE;
        }
        KINDS.put(rt, k);
        return k;
    }

    private static boolean ours(RenderType rt) { return kind(rt).flags >= 0; }

    /** The player's layers: a vertex list per layer, appended to Geometry (shadow-only) at its end. */
    private static final class Sink {
        private final Map<RenderType, Layer> layers = new LinkedHashMap<>();

        void begin() { for (Layer l : this.layers.values()) l.n = 0; }

        void discard() { begin(); }

        VertexConsumer layer(RenderType rt) { return this.layers.computeIfAbsent(rt, r -> new Layer()); }

        void end() {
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
                Geometry.addDraw(first, count, k.tex, k.flags | 4);   // 4: shadow and ray tracing only
                if (!USED.containsKey(k.tex)) {
                    // loaded now if it is not yet: the engine's hook runs inside a render pass, where textures cannot be uploaded
                    Minecraft.getInstance().getTextureManager().getTexture(k.location);
                    USED.put(k.tex, k.location);
                }
                if ((k.flags & 16) != 0 && !USED.containsKey(EntityDraws.GLINT_ARMOR)) {
                    Minecraft.getInstance().getTextureManager().getTexture(net.minecraft.client.renderer.feature.ItemFeatureRenderer.ENCHANTED_GLINT_ARMOR);
                    USED.put(EntityDraws.GLINT_ARMOR, net.minecraft.client.renderer.feature.ItemFeatureRenderer.ENCHANTED_GLINT_ARMOR);
                }
            }
        }
    }

    /** One layer's vertices: position, colour (bits), uv, block and sky light, normal. */
    private static final class Layer implements VertexConsumer {
        static final int W = 11;
        float[] v = new float[W * 256];
        int n;
        boolean open;
        int r, g, b, a, block, sky;
        float x, y, z, u, vv, nx, ny = 1, nz;

        void finish() {
            if (!this.open) return;
            this.open = false;
            if ((this.n + 1) * W > this.v.length) this.v = java.util.Arrays.copyOf(this.v, this.v.length * 2);
            int o = this.n++ * W;
            this.v[o] = this.x;
            this.v[o + 1] = this.y;
            this.v[o + 2] = this.z;
            this.v[o + 3] = Float.intBitsToFloat((Math.min(255, this.a) << 24) | (Math.min(255, this.b) << 16) | (Math.min(255, this.g) << 8) | Math.min(255, this.r));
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
        public VertexConsumer setColor(int argb) { return setColor((argb >> 16) & 255, (argb >> 8) & 255, argb & 255, argb >>> 24); }

        @Override
        public VertexConsumer setUv(float u, float v) {
            this.u = u;
            this.vv = v;
            return this;
        }

        @Override
        public VertexConsumer setUv1(int u, int v) { return this; }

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

    /** The collector the player is submitted to: its models' engine layers drawn into the sink, nothing else. */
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
}
