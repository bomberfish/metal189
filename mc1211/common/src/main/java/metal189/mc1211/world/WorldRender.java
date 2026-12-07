package metal189.mc1211.world;

import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.systems.RenderSystem;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import metal189.config.Config;
import metal189.mc1211.engine.Natives;
import metal189.mc1211.mixin.GameRendererAccessor;
import net.minecraft.client.Camera;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import it.unimi.dsi.fastutil.longs.LongSet;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.world.phys.AABB;
import net.minecraft.core.SectionPos;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import metal189.world.RainMap;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Renders the world with the engine where Minecraft would draw its terrain
 * (LevelRenderer.renderLevel, before the solid layer): terrain, sky, clouds, water and lighting
 * are drawn with Metal and composited into Minecraft's framebuffer with their depth, then
 * Minecraft's own terrain, sky and clouds are skipped (LevelRendererMixin) and it draws the
 * rest (entities, block entities, Create's Flywheel instances, particles, weather) over it.
 */
public final class WorldRender {
    private WorldRender() {}

    private static final ByteBuffer ENV = ByteBuffer.allocateDirect(256).order(ByteOrder.nativeOrder());   // commands.h EnvCmd (220 bytes)
    private static int[] ids = new int[4096];
    private static float[] offsets = new float[4096 * 3];
    private static final int[] SAMPLERS = new int[32];
    private static final RainMap RAIN_MAP = new RainMap();
    private static final float[] FOG = new float[6];
    private static boolean drawn;
    /**
     * Moving geometry for the engine (a loader's Flywheel support): called each frame before the
     * engine renders, with the camera position and partial tick; appends its quads to Geometry.
     * Null without it.
     */
    public static GeometrySource geometry;

    public interface GeometrySource {
        void collect(Vec3 camera, float partialTick);
    }

    static {
        // GL sampling of the block atlas per layer: crisp texels between mip levels
        for (int l = 0; l < 4; l++) {
            int o = l * 8;
            SAMPLERS[o] = 0x2702;                         // GL_NEAREST_MIPMAP_LINEAR
            SAMPLERS[o + 1] = 0x2600;                     // GL_NEAREST
            SAMPLERS[o + 2] = SAMPLERS[o + 3] = 0x812F;   // GL_CLAMP_TO_EDGE
            SAMPLERS[o + 4] = 1000;
            SAMPLERS[o + 5] = Float.floatToRawIntBits(-1000f);
            SAMPLERS[o + 6] = Float.floatToRawIntBits(1000f);
            SAMPLERS[o + 7] = Float.floatToRawIntBits(1f);
        }
    }

    /** The engine is to draw the world this frame (Minecraft's sky is skipped before it knows how that went). */
    public static boolean drawsWorld() { return Pipeline.advanced() && Minecraft.getInstance().level != null && AtlasMirror.ready(); }

    /** The engine drew this frame's world: Minecraft's terrain and clouds are skipped. */
    public static boolean drawn() { return drawn; }

    /** Start of LevelRenderer.renderLevel. */
    public static void beginFrame() {
        drawn = false;
        frameHead = System.nanoTime();
    }

    private static long frameHead;

    /**
     * Just before Minecraft's terrain: renders the world and composites it into the bound
     * framebuffer. `viewRotation` and `projection` are what Minecraft draws the level with.
     */
    public static void render(LevelRenderer levelRenderer, Camera camera, GameRenderer gameRenderer, Matrix4f viewRotation,
                              Matrix4f projection, float partialTick) {
        drawn = false;
        if (!drawsWorld() || !camera.isInitialized()) return;
        Minecraft mc = Minecraft.getInstance();
        long t0 = System.nanoTime();
        Materials.upload();
        Mesher.update(mc, camera.getPosition());
        long t1 = System.nanoTime();
        Terrain.drain();
        long t2 = System.nanoTime();
        writeEnv(mc, camera, gameRenderer, viewRotation, projection, partialTick);
        updateRainMap(mc.level, camera.getPosition());
        int count = visibleSections(mc, camera.getPosition(), viewRotation, projection);
        FOG[0] = RenderSystem.getShaderFogStart();
        FOG[1] = RenderSystem.getShaderFogEnd();
        float[] fc = RenderSystem.getShaderFogColor();
        FOG[2] = fc[0];
        FOG[3] = fc[1];
        FOG[4] = fc[2];
        FOG[5] = 1f;
        long t3 = System.nanoTime();
        Geometry.begin();
        if (geometry != null) {
            try {
                geometry.collect(camera.getPosition(), partialTick);
            } catch (Throwable t) {
                metal189.mc1211.Metal189.LOG.warn("metal189: moving geometry failed", t);
                geometry = null;
                Geometry.begin();
            }
        }
        try {
            net.minecraft.client.renderer.culling.Frustum frustum = new net.minecraft.client.renderer.culling.Frustum(viewRotation, projection);
            Vec3 cp = camera.getPosition();
            frustum.prepare(cp.x, cp.y, cp.z);
            EntityCapture.collect(mc, camera, partialTick, frustum);
        } catch (Throwable t) {
            metal189.mc1211.Metal189.LOG.warn("metal189: entities in engine failed", t);
            metal189.config.Config.entitiesInEngine = false;
        }
        Geometry.submit();
        RenderTarget target = mc.getMainRenderTarget();
        long t4 = System.nanoTime();
        drawn = Natives.render(ENV, ids, offsets, count, AtlasMirror.ATLAS_ID, SAMPLERS, FOG, target.width, target.height);
        long t5 = System.nanoTime();
        drawn = drawn && Natives.composite();
        if (drawn) {   // GPU time of the engine's frames (the test driver's fps command reports it)
            Natives.frameTimes(GPU_NOW);
            gpuSum += GPU_NOW[0];
            gpuFrames++;
        }
        long t6 = System.nanoTime();
        if (PROFILE) profile(t1 - t0, t2 - t1, t4 - t3, t5 - t4, t6 - t5, count, target.width, target.height, t0 - frameHead);
    }

    // -Dmetal189.profile=true: where a frame's time goes, logged every 5 seconds
    private static final boolean PROFILE = Boolean.getBoolean("metal189.profile");
    private static final double[] SUM = new double[12];
    private static final double[] GPU = new double[3];
    private static final double[] GPU_NOW = new double[3];
    public static double gpuSum;
    public static int gpuFrames;
    private static long profileStart, lastFrame;
    private static int profileFrames;

    private static void profile(long mesher, long drain, long geo, long render, long composite, int sections, int w, int h, long beforeTerrain) {
        long now = System.nanoTime();
        Natives.frameTimes(GPU);
        double[] v = {mesher / 1e6, drain / 1e6, geo / 1e6, render / 1e6, composite / 1e6, GPU[0], GPU[1], GPU[2],
            lastFrame != 0 ? (now - lastFrame) / 1e6 : 0, sections, beforeTerrain / 1e6};
        lastFrame = now;
        for (int i = 0; i < v.length; i++) SUM[i] += v[i];
        profileFrames++;
        if (profileStart == 0) profileStart = now;
        if (now - profileStart < 5_000_000_000L) return;
        double n = profileFrames;
        metal189.mc1211.Metal189.LOG.info(String.format(java.util.Locale.ROOT,
            "metal189 profile (%dx%d, %.0f sections): frame %.1f ms (%.0f fps) | mesher %.2f, uploads %.2f, moving geometry %.2f, "
                + "engine %.2f (encode %.2f, GPU %.2f, waiting %.2f), composite %.2f ms; level rendering before the terrain %.2f ms",
            w, h, SUM[9] / n, SUM[8] / n, 1000.0 / Math.max(SUM[8] / n, 1e-3), SUM[0] / n, SUM[1] / n, SUM[2] / n, SUM[3] / n, SUM[6] / n,
            SUM[5] / n, SUM[7] / n, SUM[4] / n, SUM[10] / n));
        metal189.mc1211.Metal189.LOG.info("metal189 profile: in 5 s, " + Mesher.stats());
        java.util.Arrays.fill(SUM, 0);
        profileFrames = 0;
        profileStart = now;
    }

    /**
     * The sections to draw, nearest first: those in view (Minecraft's frustum test), and all
     * within 4 sections whatever the direction (shadow casters behind the camera).
     */
    private static int visibleSections(Minecraft mc, Vec3 cam, Matrix4f viewRotation, Matrix4f projection) {
        Frustum frustum = new Frustum(viewRotation, projection);
        frustum.prepare(cam.x, cam.y, cam.z);
        int r = mc.options.getEffectiveRenderDistance();
        int cx = SectionPos.blockToSectionCoord(cam.x), cy = SectionPos.blockToSectionCoord(cam.y), cz = SectionPos.blockToSectionCoord(cam.z);
        LongSet all = Terrain.positions();
        long[] keys = new long[all.size()];
        double[] dist = new double[all.size()];
        int n = 0;
        for (long p : all) {
            int sx = SectionPos.x(p), sy = SectionPos.y(p), sz = SectionPos.z(p);
            if (Math.max(Math.abs(sx - cx), Math.abs(sz - cz)) > r) continue;
            boolean near = Math.max(Math.abs(sx - cx), Math.max(Math.abs(sy - cy), Math.abs(sz - cz))) <= 4;
            double ox = sx * 16.0, oy = sy * 16.0, oz = sz * 16.0;
            if (!near && !frustum.isVisible(new AABB(ox, oy, oz, ox + 16, oy + 16, oz + 16))) continue;
            double dx = ox + 8 - cam.x, dy = oy + 8 - cam.y, dz = oz + 8 - cam.z;
            keys[n] = p;
            dist[n] = dx * dx + dy * dy + dz * dz;
            n++;
        }
        Integer[] order = new Integer[n];
        for (int i = 0; i < n; i++) order[i] = i;
        final double[] d = dist;
        java.util.Arrays.sort(order, (a, b) -> Double.compare(d[a], d[b]));
        if (ids.length < n) {
            ids = new int[n * 2];
            offsets = new float[n * 6];
        }
        for (int i = 0; i < n; i++) {
            long p = keys[order[i]];
            ids[i] = Terrain.id(p);
            offsets[i * 3] = (float) (SectionPos.x(p) * 16.0 - cam.x);
            offsets[i * 3 + 1] = (float) (SectionPos.y(p) * 16.0 - cam.y);
            offsets[i * 3 + 2] = (float) (SectionPos.z(p) * 16.0 - cam.z);
        }
        return n;
    }

    /** The engine's EnvCmd (commands.h). */
    /** Minecraft's rain heightmap around the camera, for the engine (RainMap). */
    private static void updateRainMap(ClientLevel level, Vec3 cam) {
        if (level == null) return;
        short[] h = RAIN_MAP.update(level, (int) Math.floor(cam.x), (int) Math.floor(cam.z), (cx, cz, out) -> {
            LevelChunk c = level.getChunkSource().getChunk(cx, cz, ChunkStatus.FULL, false);
            if (c == null) return false;
            Heightmap hm = c.getOrCreateHeightmapUnprimed(Heightmap.Types.MOTION_BLOCKING);
            for (int z = 0; z < 16; z++)
                for (int x = 0; x < 16; x++) out[z * 16 + x] = hm.getFirstAvailable(x, z);
            return true;
        });
        if (h != null) Natives.setRainMap(h);
    }

    private static void writeEnv(Minecraft mc, Camera camera, GameRenderer gameRenderer, Matrix4f viewRotation, Matrix4f projection,
                                 float pt) {
        float[] m = new float[16];
        // Minecraft multiplies view bobbing and the hurt shake into the projection (base * bob);
        // the engine wants them in the view (it rebuilds positions from depth along rays through
        // the view space's origin). Same image: base * (bob * view).
        double fov = ((GameRendererAccessor) gameRenderer).metal189$getFov(camera, pt, true);
        Matrix4f base = gameRenderer.getProjectionMatrix(fov);
        Matrix4f view = new Matrix4f(base).invert().mul(projection).mul(viewRotation);
        view.get(m);
        for (int i = 0; i < 16; i++) ENV.putFloat(i * 4, m[i]);
        base.get(m);   // GL convention, as the engine draws
        for (int i = 0; i < 16; i++) ENV.putFloat(64 + i * 4, m[i]);

        Vec3 pos = camera.getPosition();
        putPos(128, pos.x);
        putPos(136, pos.y);
        putPos(144, pos.z);
        ClientLevel w = mc.level;
        float celestial = w.getTimeOfDay(pt);
        float rain = w.getRainLevel(pt), thunder = w.getThunderLevel(pt);
        Vec3 sky = w.getSkyColor(pos, pt);
        metal189.config.RainLook.sky((float) sky.x, (float) sky.y, (float) sky.z);
        ENV.putFloat(152, pt);
        ENV.putFloat(156, celestial);
        ENV.putFloat(160, sunBrightness(celestial, rain, thunder));
        ENV.putFloat(164, w.getStarBrightness(pt));
        ENV.putFloat(168, (float) sky.x);
        ENV.putFloat(172, (float) sky.y);
        ENV.putFloat(176, (float) sky.z);
        ENV.putFloat(180, rain);
        ENV.putFloat(184, thunder);
        ENV.putInt(188, w.getMoonPhase());
        int dim = w.dimension() == Level.NETHER ? -1 : w.dimension() == Level.END ? 1 : 0;
        ENV.putInt(192, dim);
        ENV.putInt(196, (int) ((celestial * 24000f + 6000f) % 24000f));
        ENV.putFloat(200, (float) ((w.getGameTime() % 1200000L) + pt) / 20f);
        FogType fog = camera.getFluidInCamera();
        ENV.putInt(204, fog == FogType.WATER ? 1 : fog == FogType.LAVA ? 2 : 0);
        ENV.putFloat(208, mc.options.getEffectiveRenderDistance() * 16f);
        ENV.putFloat(212, (float) Math.cos(Math.toRadians(camera.getYRot())));
        ENV.putInt(216, handLight(mc));
    }

    private static void putPos(int o, double v) {
        int i = (int) Math.floor(v);
        ENV.putInt(o, i);
        ENV.putFloat(o + 4, (float) (v - i));
    }

    /** 1.8.9's World.getSunBrightness, which the engine's lighting was tuned with. */
    private static float sunBrightness(float celestial, float rain, float thunder) {
        float f = 1f - ((float) Math.cos(celestial * Math.PI * 2) * 2f + 0.2f);
        f = Math.max(0f, Math.min(1f, f));
        f = 1f - f;
        f *= 1f - rain * 5f / 16f;
        f *= 1f - thunder * 5f / 16f;
        return f * 0.8f + 0.2f;
    }

    /** Light level carried by the player (held light sources, or burning). */
    private static int handLight(Minecraft mc) {
        if (mc.player == null || !Config.heldLight) return 0;
        int level = mc.player.isOnFire() ? 15 : 0;
        for (ItemStack held : new ItemStack[] {mc.player.getMainHandItem(), mc.player.getOffhandItem()}) {
            if (held.isEmpty()) continue;
            if (held.getItem() instanceof BlockItem bi) {
                var state = bi.getBlock().defaultBlockState();
                level = Math.max(level, Math.max(state.getLightEmission(), Materials.packLight(state)));
            } else if (held.is(Items.LAVA_BUCKET)) level = Math.max(level, 15);
            else if (held.is(Items.BLAZE_ROD)) level = Math.max(level, 10);
            else if (held.is(Items.GLOWSTONE_DUST) || held.is(Items.BLAZE_POWDER)) level = Math.max(level, 8);
        }
        return level;
    }
}
