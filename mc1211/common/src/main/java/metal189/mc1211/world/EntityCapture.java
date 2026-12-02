package metal189.mc1211.world;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.Set;
import metal189.config.Config;
import metal189.mc1211.Metal189;
import metal189.mc1211.mixin.RenderStateShardAccessor;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Mobs in water drawn by the engine (Mobs in Water): Minecraft draws entities after the engine's
 * world is composited, so a fish under the surface would sit on top of the water, unlit by the
 * engine. Here, before the engine renders, each entity in water is rendered by Minecraft's own
 * renderer into a capture: its solid and cutout entity layers become engine geometry (Geometry),
 * lit, shadowed and seen through the water like the sea floor. Minecraft's pass then skips just
 * those layers for it (LevelRendererMixin), so name tags, shadows and translucent layers stay as
 * they were.
 */
public final class EntityCapture {
    private EntityCapture() {}

    private static final Set<Entity> CAPTURED = Collections.newSetFromMap(new IdentityHashMap<>());
    private static final Map<RenderType, Kind> KINDS = new IdentityHashMap<>();
    private static final Sink SINK = new Sink();
    private static final PoseStack POSE = new PoseStack();
    private static boolean warned;
    private static final boolean ALL = Boolean.getBoolean("metal189.captureAllEntities");   // tests: every entity

    /** Kind of an entity render type: whether the engine draws it, and how. */
    private record Kind(int tex, int flags) {}
    private static final Kind NONE = new Kind(0, -1);

    /** Minecraft's own pass skips this entity's captured layers (it is drawn by the engine). */
    public static boolean captured(Entity e) { return !CAPTURED.isEmpty() && CAPTURED.contains(e); }

    /** A buffer source for Minecraft's own pass over a captured entity: the captured layers dropped. */
    public static MultiBufferSource without(MultiBufferSource src) {
        return rt -> kind(rt).flags >= 0 ? NOOP : src.getBuffer(rt);
    }

    /** Each frame, between Geometry.begin and submit. */
    public static void collect(Minecraft mc, Camera camera, float pt, Frustum frustum) {
        CAPTURED.clear();
        if (!Config.waterMobsInEngine || mc.level == null) return;
        EntityRenderDispatcher d = mc.getEntityRenderDispatcher();
        Vec3 cam = camera.getPosition();
        for (Entity e : mc.level.entitiesForRendering()) {
            if (e == camera.getEntity() && !camera.isDetached()) continue;
            if (!(e.isInWater() || ALL) || e.isInvisible()) continue;
            if (e.distanceToSqr(cam) > 96 * 96 || !d.shouldRender(e, frustum, cam.x, cam.y, cam.z)) continue;
            double x = Mth.lerp(pt, e.xOld, e.getX()) - cam.x, y = Mth.lerp(pt, e.yOld, e.getY()) - cam.y, z = Mth.lerp(pt, e.zOld, e.getZ()) - cam.z;
            float yaw = Mth.lerp(pt, e.yRotO, e.getYRot());
            SINK.begin();
            try {
                d.render(e, x, y, z, yaw, pt, POSE, SINK, d.getPackedLightCoords(e, pt));
            } catch (Throwable t) {
                SINK.discard();
                if (!warned) {
                    warned = true;
                    Metal189.LOG.warn("metal189: capturing {} failed (left to Minecraft)", e.getType(), t);
                }
                continue;
            }
            if (SINK.end()) CAPTURED.add(e);
        }
    }

    // a composite render type's description names its texture: "texture[Optional[ns:path](blur=..."
    private static final Pattern TEXTURE = Pattern.compile("texture\\[Optional\\[([^\\]]+)\\]");

    /** Entity layers the engine draws: solid and alpha-tested ones with one texture. */
    private static Kind kind(RenderType rt) {
        Kind k = KINDS.get(rt);
        if (k != null) return k;
        k = NONE;
        try {
            String name = ((RenderStateShardAccessor) rt).metal189$name();
            int flags = switch (name) {
                case "entity_solid" -> 0;
                case "entity_cutout", "entity_cutout_no_cull", "entity_cutout_no_cull_z_offset", "entity_smooth_cutout", "armor_cutout_no_cull" -> 1;
                default -> -1;
            };
            if (flags >= 0) {
                Matcher m = TEXTURE.matcher(rt.toString());
                ResourceLocation tex = m.find() ? ResourceLocation.tryParse(m.group(1)) : null;
                int id = tex != null ? TextureMirror.id(tex) : 0;
                if (id != 0) k = new Kind(id, flags);
            }
        } catch (Throwable t) {
            k = NONE;
        }
        KINDS.put(rt, k);
        return k;
    }

    private static final VertexConsumer NOOP = new VertexConsumer() {
        public VertexConsumer addVertex(float x, float y, float z) { return this; }
        public VertexConsumer setColor(int r, int g, int b, int a) { return this; }
        public VertexConsumer setUv(float u, float v) { return this; }
        public VertexConsumer setUv1(int u, int v) { return this; }
        public VertexConsumer setUv2(int u, int v) { return this; }
        public VertexConsumer setNormal(float x, float y, float z) { return this; }
    };

    /** Captures one entity's layers: a vertex list per layer, appended to Geometry at its end. */
    private static final class Sink implements MultiBufferSource {
        private final Map<RenderType, Layer> layers = new LinkedHashMap<>();
        private boolean any;

        void begin() {
            for (Layer l : this.layers.values()) l.n = 0;
            this.any = false;
        }

        void discard() { begin(); }

        /** Appends what was captured to Geometry; whether anything was. */
        boolean end() {
            for (Map.Entry<RenderType, Layer> e : this.layers.entrySet()) {
                Layer l = e.getValue();
                l.close();
                int quads = l.n / 4;
                if (quads == 0) continue;
                Kind k = kind(e.getKey());
                int first = Geometry.vertices(), count = quads * 4;
                long a = Geometry.reserve(count);
                for (int i = 0; i < count; i++) {
                    int o = i * Layer.W;
                    float[] f = l.v;
                    Geometry.put(a + (long) i * Geometry.STRIDE, f[o], f[o + 1], f[o + 2], Float.floatToRawIntBits(f[o + 3]), f[o + 4], f[o + 5],
                        (int) f[o + 6], (int) f[o + 7], f[o + 8], f[o + 9], f[o + 10]);
                }
                Geometry.advance(count);
                Geometry.addDraw(first, count, k.tex, k.flags);
                this.any = true;
            }
            return this.any;
        }

        @Override
        public VertexConsumer getBuffer(RenderType rt) {
            if (kind(rt).flags < 0) return NOOP;
            return this.layers.computeIfAbsent(rt, r -> new Layer());
        }
    }

    /** One layer's vertices: position, colour (bits), uv, block and sky light, normal. */
    private static final class Layer implements VertexConsumer {
        static final int W = 11;
        float[] v = new float[W * 256];
        int n;            // vertices finished
        boolean open;     // a vertex is being written
        int r, g, b, a, overlayV = 10, block, sky;
        float x, y, z, u, vv, nx, ny = 1, nz;

        private void finish() {
            if (!this.open) return;
            this.open = false;
            if ((this.n + 1) * W > this.v.length) this.v = java.util.Arrays.copyOf(this.v, this.v.length * 2);
            int rr = this.r, gg = this.g, bb = this.b;
            if (this.overlayV < 8) {   // hurt: Minecraft's red overlay
                gg = gg * 6 / 10;
                bb = bb * 6 / 10;
            }
            int o = this.n++ * W;
            this.v[o] = this.x;
            this.v[o + 1] = this.y;
            this.v[o + 2] = this.z;
            this.v[o + 3] = Float.intBitsToFloat((Math.min(255, this.a) << 24) | (Math.min(255, bb) << 16) | (Math.min(255, gg) << 8) | Math.min(255, rr));
            this.v[o + 4] = this.u;
            this.v[o + 5] = this.vv;
            this.v[o + 6] = this.block;
            this.v[o + 7] = this.sky;
            this.v[o + 8] = this.nx;
            this.v[o + 9] = this.ny;
            this.v[o + 10] = this.nz;
        }

        void close() { finish(); }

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

        public VertexConsumer setColor(int r, int g, int b, int a) {
            this.r = r;
            this.g = g;
            this.b = b;
            this.a = a;
            return this;
        }

        public VertexConsumer setUv(float u, float v) {
            this.u = u;
            this.vv = v;
            return this;
        }

        public VertexConsumer setUv1(int u, int v) {
            this.overlayV = v;
            return this;
        }

        public VertexConsumer setUv2(int u, int v) {
            this.block = u;
            this.sky = v;
            return this;
        }

        public VertexConsumer setNormal(float x, float y, float z) {
            this.nx = x;
            this.ny = y;
            this.nz = z;
            return this;
        }
    }
}
