package metal189.mc1211.world;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * Entities drawn by the engine (Entities in Engine, 1.21.1): Minecraft draws entities after the
 * engine's world is composited, so they would sit on top of it (over water too), lit flat and
 * outside ray tracing. Here, before the engine renders, each entity within 96 blocks is rendered by Minecraft's own
 * renderer, once, into a capture: its solid and cutout entity layers become engine geometry
 * (Geometry), lit, shadowed, seen through water and ray traced; everything else it drew (name
 * tag, blob shadow, translucent layers, hitbox) is kept as it was written, and Minecraft's own
 * pass replays that into its buffers in place of rendering the entity again (LevelRendererMixin).
 */
public final class EntityCapture {
    private EntityCapture() {}

    private static final Map<Entity, int[]> CAPTURED = new IdentityHashMap<>();   // entity -> its replay segments [from, to)
    // what captured entities drew that Minecraft draws: segments of recorded vertices (Rec.W floats each)
    private static final java.util.ArrayList<RenderType> SEG_TYPE = new java.util.ArrayList<>();
    private static int[] segStart = new int[64], segCount = new int[64];
    private static float[] rest = new float[Rec.W * 4096];
    private static int restN;
    private static final Map<RenderType, Kind> KINDS = new IdentityHashMap<>();
    private static final Map<RenderType, Kind> PLAYER_KINDS = new IdentityHashMap<>();   // players'
    private static final Map<RenderType, Integer> GLINTS = new IdentityHashMap<>();   // glint layers: their draw flag (0: not one)
    static final int GLINT_ARMOR = 0x51FFFF00, GLINT_ITEM = 0x51FFFF01;   // advanced.h kGlintTexArmor, kGlintTexItem
    private static final Sink SINK = new Sink();
    private static final PoseStack POSE = new PoseStack();
    private static boolean warned;

    /** Kind of an entity render type: whether the engine draws it, and how. */
    private record Kind(int tex, int flags) {}
    private static final Kind NONE = new Kind(0, -1);

    /**
     * Minecraft's own pass, for an entity: when it was captured, what it drew besides the engine's
     * layers goes into Minecraft's buffers as it was recorded (no second render). False: render it.
     */
    public static boolean replay(Entity e, MultiBufferSource src) {
        int[] r = CAPTURED.isEmpty() ? null : CAPTURED.get(e);
        if (r == null) return false;
        for (int s = r[0]; s < r[1]; s++) {
            VertexConsumer vc = src.getBuffer(SEG_TYPE.get(s));
            float[] f = rest;
            for (int i = 0, o = segStart[s] * Rec.W; i < segCount[s]; i++, o += Rec.W) {
                int c = Float.floatToRawIntBits(f[o + 3]), uv1 = Float.floatToRawIntBits(f[o + 6]), uv2 = Float.floatToRawIntBits(f[o + 7]);
                vc.addVertex(f[o], f[o + 1], f[o + 2])
                    .setColor(c & 0xFF, (c >>> 8) & 0xFF, (c >>> 16) & 0xFF, c >>> 24)
                    .setUv(f[o + 4], f[o + 5])
                    .setUv1((short) uv1, uv1 >> 16)
                    .setUv2((short) uv2, uv2 >> 16)
                    .setNormal(f[o + 8], f[o + 9], f[o + 10]);
            }
        }
        return true;
    }

    /** Each frame, between Geometry.begin and submit. */
    public static void collect(Minecraft mc, Camera camera, float pt, Frustum frustum) {
        CAPTURED.clear();
        SEG_TYPE.clear();
        restN = 0;
        if (!Config.entitiesInEngine || mc.level == null) return;
        EntityRenderDispatcher d = mc.getEntityRenderDispatcher();
        Vec3 cam = camera.getPosition();
        for (Entity e : mc.level.entitiesForRendering()) {
            boolean self = e == camera.getEntity() && !camera.isDetached();   // first person: shadow and ray tracing only (Player Shadow)
            if (self && !Config.playerShadow) continue;
            if (e.isInvisible() || mc.shouldEntityAppearGlowing(e)) continue;   // (a glowing outline needs Minecraft's whole model)
            if (!self && (e.distanceToSqr(cam) > 96 * 96 || !d.shouldRender(e, frustum, cam.x, cam.y, cam.z))) continue;
            double x = Mth.lerp(pt, e.xOld, e.getX()) - cam.x, y = Mth.lerp(pt, e.yOld, e.getY()) - cam.y, z = Mth.lerp(pt, e.zOld, e.getZ()) - cam.z;
            float yaw = Mth.lerp(pt, e.yRotO, e.getYRot());
            SINK.begin(self, e instanceof net.minecraft.world.entity.player.Player);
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
            int from = SEG_TYPE.size();
            if (SINK.end() && !self) CAPTURED.put(e, new int[] {from, SEG_TYPE.size()});
            else {   // nothing for the engine: Minecraft renders it as usual
                while (SEG_TYPE.size() > from) SEG_TYPE.remove(SEG_TYPE.size() - 1);
                restN = from == 0 ? 0 : segStart[from - 1] + segCount[from - 1];
            }
        }
    }

    // a composite render type's description names its texture: "texture[Optional[ns:path](blur=..."
    private static final Pattern TEXTURE = Pattern.compile("texture\\[Optional\\[([^\\]]+)\\]");

    /**
     * Entity layers the engine draws: solid and alpha-tested ones with one texture. For players
     * also entity_translucent, as they are drawn (skin layers with holes), alpha-tested: skins
     * are opaque or clear (an invisible player is not captured).
     */
    private static Kind kind(RenderType rt, boolean player) {
        Map<RenderType, Kind> kinds = player ? PLAYER_KINDS : KINDS;
        Kind k = kinds.get(rt);
        if (k != null) return k;
        k = NONE;
        try {
            String name = ((RenderStateShardAccessor) rt).metal189$name();
            int flags = switch (name) {
                case "entity_solid" -> 0;
                case "entity_cutout", "entity_cutout_no_cull", "entity_cutout_no_cull_z_offset", "entity_smooth_cutout", "armor_cutout_no_cull" -> 1;
                case "entity_translucent" -> player ? 1 : -1;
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
        kinds.put(rt, k);
        return k;
    }

    /**
     * A glint layer's draw flag for the layers beneath it, its texture mirrored for the engine:
     * 16 armor's, 32 an item's. (Minecraft's glint, drawn depth-equal over what the engine drew, would
     * not show: the engine draws it.)
     */
    private static int glint(RenderType rt) {
        Integer g = GLINTS.get(rt);
        if (g != null) return g;
        int v = 0;
        try {
            String name = ((RenderStateShardAccessor) rt).metal189$name();
            if (name.equals("armor_entity_glint") || name.equals("armor_glint"))
                v = TextureMirror.fixed(GLINT_ARMOR, net.minecraft.client.renderer.entity.ItemRenderer.ENCHANTED_GLINT_ENTITY) ? 16 : 0;
            else if (name.equals("entity_glint") || name.equals("entity_glint_direct"))
                v = TextureMirror.fixed(GLINT_ITEM, net.minecraft.client.renderer.entity.ItemRenderer.ENCHANTED_GLINT_ITEM) ? 32 : 0;
        } catch (Throwable t) {
            v = 0;
        }
        GLINTS.put(rt, v);
        return v;
    }

    private static long posKey(float[] f, int o) {
        return ((long) Float.floatToRawIntBits(f[o]) * 31L + Float.floatToRawIntBits(f[o + 1])) * 31L + Float.floatToRawIntBits(f[o + 2]);
    }

    /** Appends a recorded layer Minecraft draws to this frame's replay segments. */
    private static void keep(RenderType rt, Rec r) {
        int n = SEG_TYPE.size();
        if (n == segStart.length) {
            segStart = java.util.Arrays.copyOf(segStart, n * 2);
            segCount = java.util.Arrays.copyOf(segCount, n * 2);
        }
        if ((restN + r.n) * Rec.W > rest.length) rest = java.util.Arrays.copyOf(rest, Math.max(rest.length * 2, (restN + r.n) * Rec.W));
        System.arraycopy(r.v, 0, rest, restN * Rec.W, r.n * Rec.W);
        SEG_TYPE.add(rt);
        segStart[n] = restN;
        segCount[n] = r.n;
        restN += r.n;
    }

    /** Captures one entity's layers: a vertex list per layer, appended to Geometry at its end. */
    private static final class Sink implements MultiBufferSource {
        private final Map<RenderType, Layer> layers = new LinkedHashMap<>();
        private final Map<RenderType, Rec> others = new LinkedHashMap<>();   // layers Minecraft draws, recorded
        private final Map<Long, Integer> glinted = new HashMap<>();   // quads a glint layer covers (first vertex) -> its flag
        private final java.util.Set<Long> matched = new java.util.HashSet<>();   // of those, the ones the engine draws
        private boolean any, shadowOnly, player;

        void begin(boolean shadowOnly, boolean player) {
            for (Layer l : this.layers.values()) l.n = 0;
            for (Rec r : this.others.values()) r.n = 0;
            this.any = false;
            this.shadowOnly = shadowOnly;
            this.player = player;
        }

        void discard() { begin(false, false); }

        /** Appends what was captured to Geometry; whether anything was. */
        boolean end() {
            // enchanted parts: Minecraft writes them to their layer and a glint layer at once (the same
            // vertices), which it draws over them; the engine draws those quads with the glint, and the
            // glint layer keeps only the rest (a held item's)
            this.glinted.clear();
            this.matched.clear();
            for (Map.Entry<RenderType, Rec> e : this.others.entrySet()) {
                Rec r = e.getValue();
                if (r.n < 4) continue;
                int g = glint(e.getKey());
                if (g == 0) continue;
                r.close();
                for (int q = 0; q + 3 < r.n; q += 4) this.glinted.put(posKey(r.v, q * Rec.W), g);
            }
            for (Map.Entry<RenderType, Layer> e : this.layers.entrySet()) {
                Layer l = e.getValue();
                l.close();
                int quads = l.n / 4;
                if (quads == 0) continue;
                Kind k = kind(e.getKey(), this.player);
                int first = Geometry.vertices(), count = quads * 4;
                long a = Geometry.reserve(count);
                for (int i = 0; i < count; i++) {
                    int o = i * Layer.W;
                    float[] f = l.v;
                    Geometry.put(a + (long) i * Geometry.STRIDE, f[o], f[o + 1], f[o + 2], Float.floatToRawIntBits(f[o + 3]), f[o + 4], f[o + 5],
                        (int) f[o + 6], (int) f[o + 7], f[o + 8], f[o + 9], f[o + 10]);
                }
                Geometry.advance(count);
                int flags = k.flags | (this.shadowOnly ? 4 : 0);
                if (this.glinted.isEmpty()) Geometry.addDraw(first, count, k.tex, flags);
                else   // runs of quads with and without a glint
                    for (int q = 0; q < quads; ) {
                        Integer g0 = this.glinted.get(posKey(l.v, q * 4 * Layer.W));
                        if (g0 != null) this.matched.add(posKey(l.v, q * 4 * Layer.W));
                        int run = q + 1;
                        while (run < quads && java.util.Objects.equals(this.glinted.get(posKey(l.v, run * 4 * Layer.W)), g0)) run++;
                        for (int m = q + 1; m < run && g0 != null; m++) this.matched.add(posKey(l.v, m * 4 * Layer.W));
                        Geometry.addDraw(first + q * 4, (run - q) * 4, k.tex, flags | (g0 != null ? g0 : 0));
                        q = run;
                    }
                this.any = true;
            }
            if (this.any && !this.shadowOnly)
                for (Map.Entry<RenderType, Rec> e : this.others.entrySet()) {
                    Rec r = e.getValue();
                    r.close();
                    if (!this.matched.isEmpty() && glint(e.getKey()) != 0) {   // the engine draws these quads' glint
                        int kept = 0;
                        for (int q = 0; q + 3 < r.n; q += 4) {
                            if (this.matched.contains(posKey(r.v, q * Rec.W))) continue;
                            System.arraycopy(r.v, q * Rec.W, r.v, kept * Rec.W, 4 * Rec.W);
                            kept += 4;
                        }
                        r.n = kept;
                    }
                    if (r.n > 0) keep(e.getKey(), r);
                }
            return this.any;
        }

        @Override
        public VertexConsumer getBuffer(RenderType rt) {
            if (kind(rt, this.player).flags < 0) return this.others.computeIfAbsent(rt, r -> new Rec());
            return this.layers.computeIfAbsent(rt, r -> new Layer());
        }
    }

    /** A layer Minecraft draws, recorded as written: position, colour, uv, overlay, light, normal. */
    private static final class Rec implements VertexConsumer {
        static final int W = 11;
        float[] v = new float[W * 64];
        int n;
        boolean open;
        int color, uv1, uv2;
        float x, y, z, u, vv, nx, ny = 1, nz;

        private void finish() {
            if (!this.open) return;
            this.open = false;
            if ((this.n + 1) * W > this.v.length) this.v = java.util.Arrays.copyOf(this.v, this.v.length * 2);
            int o = this.n++ * W;
            float[] f = this.v;
            f[o] = this.x;
            f[o + 1] = this.y;
            f[o + 2] = this.z;
            f[o + 3] = Float.intBitsToFloat(this.color);
            f[o + 4] = this.u;
            f[o + 5] = this.vv;
            f[o + 6] = Float.intBitsToFloat(this.uv1);
            f[o + 7] = Float.intBitsToFloat(this.uv2);
            f[o + 8] = this.nx;
            f[o + 9] = this.ny;
            f[o + 10] = this.nz;
        }

        void close() { finish(); }

        public VertexConsumer addVertex(float x, float y, float z) {
            finish();
            this.open = true;
            this.x = x;
            this.y = y;
            this.z = z;
            this.color = -1;
            this.u = this.vv = 0;
            this.uv1 = 10 << 16;   // OverlayTexture.NO_OVERLAY
            this.uv2 = 0;
            this.nx = this.nz = 0;
            this.ny = 1;
            return this;
        }

        public VertexConsumer setColor(int r, int g, int b, int a) {
            this.color = (a & 0xFF) << 24 | (b & 0xFF) << 16 | (g & 0xFF) << 8 | (r & 0xFF);
            return this;
        }

        public VertexConsumer setUv(float u, float v) {
            this.u = u;
            this.vv = v;
            return this;
        }

        public VertexConsumer setUv1(int u, int v) {
            this.uv1 = (u & 0xFFFF) | v << 16;
            return this;
        }

        public VertexConsumer setUv2(int u, int v) {
            this.uv2 = (u & 0xFFFF) | v << 16;
            return this;
        }

        public VertexConsumer setNormal(float x, float y, float z) {
            this.nx = x;
            this.ny = y;
            this.nz = z;
            return this;
        }
    }

    /** One layer's vertices: position, colour (bits), uv, block and sky light, normal. */
    private static final class Layer implements VertexConsumer {
        static final int W = 11;
        float[] v = new float[W * 256];
        int n;            // vertices finished
        boolean open;     // a vertex is being written
        int r, g, b, a, overlayU, overlayV = 10, block, sky;
        float x, y, z, u, vv, nx, ny = 1, nz;

        private void finish() {
            if (!this.open) return;
            this.open = false;
            if ((this.n + 1) * W > this.v.length) this.v = java.util.Arrays.copyOf(this.v, this.v.length * 2);
            int rr = this.r, gg = this.g, bb = this.b;
            // Minecraft's overlay, as its entity shader applies it: mix(overlay.rgb, colour, overlay.a)
            if (this.overlayV < 8) {   // hurt: red, alpha 178
                rr = (77 * 255 + 178 * rr) / 255;
                gg = gg * 178 / 255;
                bb = bb * 178 / 255;
            } else if (this.overlayU > 0) {   // a creeper about to blow: white, alpha 1 - u/15 * 0.75
                int k = (int) ((1f - Math.min(this.overlayU, 15) / 15f * 0.75f) * 255f);
                rr = ((255 - k) * 255 + k * rr) / 255;
                gg = ((255 - k) * 255 + k * gg) / 255;
                bb = ((255 - k) * 255 + k * bb) / 255;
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
            this.overlayU = 0;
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
            this.overlayU = u;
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
