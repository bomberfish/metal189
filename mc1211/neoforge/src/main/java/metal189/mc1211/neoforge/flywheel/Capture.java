package metal189.mc1211.neoforge.flywheel;

import dev.engine_room.flywheel.api.material.Material;
import dev.engine_room.flywheel.api.model.Mesh;
import dev.engine_room.flywheel.api.model.Model;
import dev.engine_room.flywheel.api.vertex.MutableVertexList;
import dev.engine_room.flywheel.backend.engine.EngineImpl;
import dev.engine_room.flywheel.backend.engine.InstancerKey;
import dev.engine_room.flywheel.backend.engine.embed.EmbeddedEnvironment;
import dev.engine_room.flywheel.backend.engine.embed.Environment;
import dev.engine_room.flywheel.backend.mixin.LevelRendererAccessor;
import dev.engine_room.flywheel.backend.util.AtomicBitSet;
import dev.engine_room.flywheel.lib.instance.ColoredLitInstance;
import dev.engine_room.flywheel.lib.instance.OrientedInstance;
import dev.engine_room.flywheel.lib.instance.PosedInstance;
import dev.engine_room.flywheel.lib.instance.ShadowInstance;
import dev.engine_room.flywheel.lib.instance.TransformedInstance;
import dev.engine_room.flywheel.lib.material.CutoutShaders;
import java.lang.reflect.Field;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import metal189.mc1211.Metal189;
import metal189.mc1211.engine.Natives;
import metal189.mc1211.neoforge.flywheel.mixin.BaseInstancerAccessor;
import metal189.mc1211.neoforge.flywheel.mixin.EmbeddedEnvironmentAccessor;
import metal189.mc1211.world.TextureMirror;
import net.minecraft.client.Minecraft;
import net.minecraft.core.Vec3i;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.lwjgl.system.MemoryUtil;

/**
 * Each frame, before the engine renders: Flywheel's instances as camera-relative quads for the
 * engine (Natives.setGeometry), so Create's shafts, cogs, belts, fluids and contraptions are lit,
 * shadowed and ray traced with the world. Every instance type is placed as its own vertex shader
 * would place it (Flywheel's transformed, posed and oriented instances; Create's rotating,
 * scrolling, scrolling-transformed and fluid ones), then by its visual embedding (a contraption's
 * pose), relative to the camera. Types it does not know are left out (and logged once).
 */
public final class Capture {
    private Capture() {}

    private static final int STRIDE = 32;
    private static boolean lastOk;
    private static ByteBuffer buf = MemoryUtil.memAlloc(1 << 20);
    private static int vertices;
    private static int[] draws = new int[5 * 64];
    private static int drawCount;
    private static final Map<Mesh, Quads> MESHES = new WeakHashMap<>();
    private static final Set<Class<?>> WARNED = new HashSet<>();
    private static final Map<Class<?>, Kind> KINDS = new HashMap<>();
    private static final java.util.List<String> IGNORED = java.util.List.of(System.getProperty("metal189.flywheelIgnore", "").split("[,+]"));
    // Flywheel lights contraptions (and other unlit meshes) from its own copy of the level's light,
    // in its shaders; here the level is asked instead, once per block per frame
    private static final it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap LIGHT = new it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap();
    private static final net.minecraft.core.BlockPos.MutableBlockPos POS = new net.minecraft.core.BlockPos.MutableBlockPos();
    private static int rox, roy, roz;

    // the (instancer, mesh) pairs the engine drew this frame: bit i of an instancer's mask, mesh i of its model
    private static final java.util.IdentityHashMap<Object, Long> CAPTURED = new java.util.IdentityHashMap<>();

    /**
     * Flywheel is to skip this draw (InstancedDrawMixin): the engine drew the instancer's mesh this
     * frame. Everything else (types metal189 does not know, other meshes, translucent materials, a
     * frame the engine did not draw) Flywheel still draws itself, with its own lighting.
     */
    public static boolean drawnByEngine(Object instancer, int meshIndex) {
        if (!lastOk || !metal189.mc1211.world.WorldRender.drawn() || meshIndex < 0 || meshIndex >= 64) return false;
        Long mask = CAPTURED.get(instancer);
        return mask != null && (mask & (1L << meshIndex)) != 0;
    }

    static void collect(Vec3 cam, float partialTick) {
        lastOk = false;
        vertices = 0;
        drawCount = 0;
        CAPTURED.clear();
        MetalEngine me = MetalEngine.current;
        if (me == null || !(me.delegate instanceof EngineImpl impl)) {
            Natives.setGeometry(0L, 0L, draws, 0);
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        float ticks = ((LevelRendererAccessor) mc.levelRenderer).flywheel$getTicks() + partialTick;
        Vec3i ro = impl.renderOrigin();
        rox = ro.getX();
        roy = ro.getY();
        roz = ro.getZ();
        LIGHT.clear();
        float ox = (float) (ro.getX() - cam.x), oy = (float) (ro.getY() - cam.y), oz = (float) (ro.getZ() - cam.z);
        Matrix4f m = new Matrix4f(), envPose = new Matrix4f();
        Matrix3f n = new Matrix3f();
        Quaternionf q = new Quaternionf();
        for (var e : impl.drawManager().instancers().entrySet()) {
            InstancerKey<?> key = e.getKey();
            if (!(e.getValue() instanceof BaseInstancerAccessor acc)) continue;
            Object[] list;
            synchronized (acc.metal189$lock()) {
                list = acc.metal189$instances().toArray();
            }
            if (list.length == 0) continue;
            Kind kind = kind(list[0]);
            if (kind == null || kind == Kind.SKIP) continue;
            boolean embedded = environmentPose(key.environment(), envPose);
            AtomicBitSet deleted = acc.metal189$deleted();
            Model model = key.model();
            java.util.List<Model.ConfiguredMesh> meshes = model.meshes();
            long mask = 0;
            for (int mi = 0; mi < meshes.size() && mi < 64; mi++) {
                Model.ConfiguredMesh cm = meshes.get(mi);
                Material mat = cm.material();
                // translucent materials stay with Flywheel (the engine's moving geometry is opaque)
                if (mat.transparency() != dev.engine_room.flywheel.api.material.Transparency.OPAQUE) continue;
                Quads mesh = quads(cm.mesh());
                if (mesh == null) continue;
                int tex = TextureMirror.id(mat.texture());
                if (tex == 0) continue;
                mask |= 1L << mi;
                int flags = mat.cutout() != CutoutShaders.OFF ? 1 : 0;
                int first = vertices;
                for (int i = 0; i < list.length; i++) {
                    if (list[i] == null || deleted.get(i)) continue;
                    emit(kind, list[i], mesh, embedded ? envPose : null, ox, oy, oz, ticks, m, n, q);
                }
                if (vertices > first) addDraw(first, vertices - first, tex, flags);
            }
            if (mask != 0) CAPTURED.put(e.getValue(), mask);
        }
        Natives.setGeometry(MemoryUtil.memAddress(buf), (long) vertices * STRIDE, draws, drawCount);
        lastOk = true;
    }

    /** A visual embedding's composed pose (parents first) into `out`; false for the global environment. */
    private static boolean environmentPose(Environment env, Matrix4f out) {
        if (!(env instanceof EmbeddedEnvironment emb)) return false;
        EmbeddedEnvironmentAccessor a = (EmbeddedEnvironmentAccessor) (Object) emb;
        EmbeddedEnvironment parent = a.metal189$parent();
        if (parent != null && environmentPose(parent, out)) out.mul(a.metal189$pose());
        else out.set(a.metal189$pose());
        return true;
    }

    private static void addDraw(int first, int count, int tex, int flags) {
        if ((drawCount + 1) * 5 > draws.length) draws = java.util.Arrays.copyOf(draws, draws.length * 2);
        int o = drawCount++ * 5;
        draws[o] = first;
        draws[o + 1] = count;
        draws[o + 2] = tex;
        draws[o + 3] = flags;
        draws[o + 4] = 0;
    }

    // ---- instance types ----

    private enum Kind { TRANSFORMED, POSED, ORIENTED, ROTATING, SCROLLING, SCROLLING_TRANSFORMED, FLUID, SKIP }

    private static Kind kind(Object instance) {
        Class<?> c = instance.getClass();
        return KINDS.computeIfAbsent(c, k -> {
            String name = k.getName();
            Kind kind = switch (name) {
                case "com.simibubi.create.content.kinetics.base.RotatingInstance" -> Kind.ROTATING;
                case "com.simibubi.create.content.processing.burner.ScrollInstance" -> Kind.SCROLLING;
                case "com.simibubi.create.content.processing.burner.ScrollTransformedInstance" -> Kind.SCROLLING_TRANSFORMED;
                case "com.simibubi.create.content.fluids.FluidInstance" -> Kind.FLUID;
                default -> instance instanceof ShadowInstance ? Kind.SKIP
                    : instance instanceof TransformedInstance ? Kind.TRANSFORMED
                    : instance instanceof PosedInstance ? Kind.POSED
                    : instance instanceof OrientedInstance ? Kind.ORIENTED : null;
            };
            // -Dmetal189.flywheelIgnore=ROTATING+POSED...: leave kinds to Flywheel (tests of the fallback)
            if (kind != null && IGNORED.contains(kind.name())) kind = null;
            if (kind == null && WARNED.add(k)) Metal189.LOG.warn("metal189: Flywheel instance type {} is drawn by Flywheel, not the engine", name);
            return kind;
        });
    }

    // Create's instance fields (public), looked up by name: metal189 does not depend on Create
    private static final Map<String, Field> FIELDS = new HashMap<>();

    private static float f(Object o, String field) {
        try {
            return field(o, field).getFloat(o);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Object obj(Object o, String field) {
        try {
            return field(o, field).get(o);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static Field field(Object o, String name) throws NoSuchFieldException {
        String key = o.getClass().getName() + "#" + name;
        Field f = FIELDS.get(key);
        if (f == null) {
            f = o.getClass().getField(name);
            FIELDS.put(key, f);
        }
        return f;
    }

    private static float fract(float x) { return x - (float) Math.floor(x); }

    /** One instance of one mesh: its quads placed, coloured and lit as its type's vertex shader does. */
    private static void emit(Kind kind, Object inst, Quads mesh, Matrix4f env, float ox, float oy, float oz, float ticks,
                             Matrix4f m, Matrix3f n, Quaternionf q) {
        float du = 0, dv = 0, scaleY = 1, v0 = 0, vScale = 0;
        boolean replaceColor = false;
        switch (kind) {
            case TRANSFORMED -> m.set(((TransformedInstance) inst).pose);
            case POSED -> m.set(((PosedInstance) inst).pose);
            case ORIENTED -> {
                OrientedInstance o = (OrientedInstance) inst;
                m.translation(o.posX + o.pivotX, o.posY + o.pivotY, o.posZ + o.pivotZ).rotate(o.rotation)
                    .translate(-o.pivotX, -o.pivotY, -o.pivotZ);
            }
            case ROTATING -> {
                // degrees = offset + seconds * speed about the axis (bytes, 127 = 1), after the instance's rotation
                float deg = f(inst, "rotationOffset") + ticks / 20f * f(inst, "rotationalSpeed");
                float a = (float) Math.toRadians(deg) * 0.5f, s = (float) Math.sin(a), c = (float) Math.cos(a);
                float ax = axis(inst, "rotationAxisX"), ay = axis(inst, "rotationAxisY"), az = axis(inst, "rotationAxisZ");
                q.set(ax * s, ay * s, az * s, c);
                m.translation(f(inst, "x") + .5f, f(inst, "y") + .5f, f(inst, "z") + .5f).rotate(q)
                    .rotate((Quaternionf) obj(inst, "rotation")).translate(-.5f, -.5f, -.5f);
            }
            case SCROLLING -> {
                m.translation(f(inst, "x") + .5f, f(inst, "y") + .5f, f(inst, "z") + .5f).rotate((Quaternionf) obj(inst, "rotation"))
                    .translate(-.5f, -.5f, -.5f);
                du = f(inst, "diffU") + fract(f(inst, "speedU") * ticks + f(inst, "offsetU")) * f(inst, "scaleU");
                dv = f(inst, "diffV") + fract(f(inst, "speedV") * ticks + f(inst, "offsetV")) * f(inst, "scaleV");
            }
            case SCROLLING_TRANSFORMED -> {
                m.set(((TransformedInstance) inst).pose);
                du = f(inst, "diffU") + fract(f(inst, "speedU") * ticks + f(inst, "offsetU")) * f(inst, "scaleU");
                dv = f(inst, "diffV") + fract(f(inst, "speedV") * ticks + f(inst, "offsetV")) * f(inst, "scaleV");
            }
            case FLUID -> {
                m.set(((TransformedInstance) inst).pose);
                scaleY = f(inst, "progress");
                v0 = f(inst, "v0");
                vScale = f(inst, "vScale");
                replaceColor = true;
            }
            default -> {
                return;
            }
        }
        if (env != null) m.mulLocal(env);
        m.normal(n);
        int ir = 255, ig = 255, ib = 255, ia = 255, light = 0;
        if (inst instanceof ColoredLitInstance cl) {
            ir = cl.red & 255;
            ig = cl.green & 255;
            ib = cl.blue & 255;
            ia = cl.alpha & 255;
            light = cl.light;
        }
        int iBlock = light & 0xFFFF, iSky = (light >>> 16) & 0xFFFF;
        ensure(vertices + mesh.count);
        long base = MemoryUtil.memAddress(buf) + (long) vertices * STRIDE;
        for (int v = 0; v < mesh.count; v++) {
            float lx = mesh.x[v], ly = mesh.y[v] * scaleY, lz = mesh.z[v];
            float px = m.m00() * lx + m.m10() * ly + m.m20() * lz + m.m30();
            float py = m.m01() * lx + m.m11() * ly + m.m21() * lz + m.m31();
            float pz = m.m02() * lx + m.m12() * ly + m.m22() * lz + m.m32();
            float nx = n.m00 * mesh.nx[v] + n.m10 * mesh.ny[v] + n.m20 * mesh.nz[v];
            float ny = n.m01 * mesh.nx[v] + n.m11 * mesh.ny[v] + n.m21 * mesh.nz[v];
            float nz = n.m02 * mesh.nx[v] + n.m12 * mesh.ny[v] + n.m22 * mesh.nz[v];
            float nl = (float) Math.sqrt(nx * nx + ny * ny + nz * nz);
            if (nl > 1e-6f) {
                nx /= nl;
                ny /= nl;
                nz /= nl;
            }
            int r, g, b, al;
            if (replaceColor) {
                r = ir;
                g = ig;
                b = ib;
                al = ia;
            } else {
                r = Math.round(mesh.r[v] * ir);
                g = Math.round(mesh.g[v] * ig);
                b = Math.round(mesh.b[v] * ib);
                al = Math.round(mesh.a[v] * ia);
            }
            int ml = mesh.light[v];
            if (ml == 0 && light == 0) ml = levelLight(px + nx * 0.5f, py + ny * 0.5f, pz + nz * 0.5f);   // just off the face
            int block = Math.min(240, Math.max(iBlock, ml & 0xFFFF)), sky = Math.min(240, Math.max(iSky, (ml >>> 16) & 0xFFFF));
            long a = base + (long) v * STRIDE;
            MemoryUtil.memPutFloat(a, px + ox);
            MemoryUtil.memPutFloat(a + 4, py + oy);
            MemoryUtil.memPutFloat(a + 8, pz + oz);
            MemoryUtil.memPutInt(a + 12, (Math.min(255, al) << 24) | (Math.min(255, b) << 16) | (Math.min(255, g) << 8) | Math.min(255, r));
            MemoryUtil.memPutFloat(a + 16, mesh.u[v] + du);
            MemoryUtil.memPutFloat(a + 20, replaceColor ? v0 + ly * vScale : mesh.v[v] + dv);
            MemoryUtil.memPutShort(a + 24, (short) block);
            MemoryUtil.memPutShort(a + 26, (short) sky);
            MemoryUtil.memPutByte(a + 28, (byte) Math.round(nx * 127f));
            MemoryUtil.memPutByte(a + 29, (byte) Math.round(ny * 127f));
            MemoryUtil.memPutByte(a + 30, (byte) Math.round(nz * 127f));
            MemoryUtil.memPutByte(a + 31, (byte) 0);
        }
        vertices += mesh.count;
    }

    /** The level's packed light at a position relative to Flywheel's render origin. */
    private static int levelLight(float x, float y, float z) {
        int bx = rox + (int) Math.floor(x), by = roy + (int) Math.floor(y), bz = roz + (int) Math.floor(z);
        long key = net.minecraft.core.BlockPos.asLong(bx, by, bz);
        int l = LIGHT.getOrDefault(key, -1);
        if (l == -1) {
            Minecraft mc = Minecraft.getInstance();
            l = mc.level != null ? net.minecraft.client.renderer.LevelRenderer.getLightColor(mc.level, POS.set(bx, by, bz)) : 0;
            LIGHT.put(key, l);
        }
        return l;
    }

    private static float axis(Object inst, String field) {
        try {
            return field(inst, field).getByte(inst) / 127f;
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException(e);
        }
    }

    private static void ensure(int vertexCount) {
        long need = (long) vertexCount * STRIDE;
        if (need <= buf.capacity()) return;
        buf = MemoryUtil.memRealloc(buf, (int) Math.min(Integer.MAX_VALUE - 8, Math.max(need, (long) buf.capacity() * 2)));
    }

    // ---- meshes ----

    /** A Flywheel mesh read once: its quads (meshes with another index sequence are left out). */
    private static Quads quads(Mesh mesh) {
        if (MESHES.containsKey(mesh)) return MESHES.get(mesh);
        Quads q = null;
        int count = mesh.vertexCount();
        if (count > 0 && count % 4 == 0 && mesh.indexSequence().getClass().getSimpleName().equals("QuadIndexSequence")) {
            q = new Quads(count);
            mesh.write(q);
        } else if (WARNED.add(mesh.getClass())) {
            Metal189.LOG.warn("metal189: a Flywheel mesh ({}) is not made of quads; not drawn by the engine", mesh.getClass().getName());
        }
        MESHES.put(mesh, q);
        return q;
    }

    /** A mesh's vertices, as Flywheel writes them. */
    private static final class Quads implements MutableVertexList {
        final int count;
        final float[] x, y, z, r, g, b, a, u, v, nx, ny, nz;
        final int[] light, overlay;

        Quads(int count) {
            this.count = count;
            x = new float[count]; y = new float[count]; z = new float[count];
            r = new float[count]; g = new float[count]; b = new float[count]; a = new float[count];
            u = new float[count]; v = new float[count];
            nx = new float[count]; ny = new float[count]; nz = new float[count];
            light = new int[count];
            overlay = new int[count];
            java.util.Arrays.fill(r, 1f);
            java.util.Arrays.fill(g, 1f);
            java.util.Arrays.fill(b, 1f);
            java.util.Arrays.fill(a, 1f);
        }

        @Override public float x(int i) { return x[i]; }
        @Override public float y(int i) { return y[i]; }
        @Override public float z(int i) { return z[i]; }
        @Override public float r(int i) { return r[i]; }
        @Override public float g(int i) { return g[i]; }
        @Override public float b(int i) { return b[i]; }
        @Override public float a(int i) { return a[i]; }
        @Override public float u(int i) { return u[i]; }
        @Override public float v(int i) { return v[i]; }
        @Override public int overlay(int i) { return overlay[i]; }
        @Override public int light(int i) { return light[i]; }
        @Override public float normalX(int i) { return nx[i]; }
        @Override public float normalY(int i) { return ny[i]; }
        @Override public float normalZ(int i) { return nz[i]; }
        @Override public int vertexCount() { return count; }
        @Override public void x(int i, float f) { x[i] = f; }
        @Override public void y(int i, float f) { y[i] = f; }
        @Override public void z(int i, float f) { z[i] = f; }
        @Override public void r(int i, float f) { r[i] = f; }
        @Override public void g(int i, float f) { g[i] = f; }
        @Override public void b(int i, float f) { b[i] = f; }
        @Override public void a(int i, float f) { a[i] = f; }
        @Override public void u(int i, float f) { u[i] = f; }
        @Override public void v(int i, float f) { v[i] = f; }
        @Override public void overlay(int i, int o) { overlay[i] = o; }
        @Override public void light(int i, int l) { light[i] = l; }
        @Override public void normalX(int i, float f) { nx[i] = f; }
        @Override public void normalY(int i, float f) { ny[i] = f; }
        @Override public void normalZ(int i, float f) { nz[i] = f; }
    }
}
