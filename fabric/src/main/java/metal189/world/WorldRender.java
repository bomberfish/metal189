package metal189.world;

import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import metal189.backend.MtlDevice;
import metal189.backend.MtlEncoder;
import metal189.backend.MtlTextureView;
import metal189.config.Config;
import metal189.engine.Eng;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.material.FogType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;

/**
 * Renders the world with the engine when Minecraft opens its "Main" pass: terrain, sky,
 * clouds, water and lighting go into the main target, and that pass then skips Minecraft's own
 * terrain and clouds (MtlPipeline.engineDrawn) and draws the rest (entities, particles, ...)
 * over the result. Minecraft's sky is not drawn (SkyRendererMixin).
 */
public final class WorldRender implements MtlEncoder.FrameListener {
    public static final WorldRender INSTANCE = new WorldRender();
    private static final int ATLAS_ID = 0x40000001;   // engine texture id of the block atlas
    private final MemorySegment env = Arena.global().allocate(256);   // commands.h EnvCmd (220 bytes)
    private int[] ids = new int[4096];
    private float[] offsets = new float[4096 * 3];
    private final float[] depthAB = new float[2];
    private final int[] samplers = new int[32];
    private final float[] fog = new float[6];
    private static final RainMap RAIN_MAP = new RainMap();

    /** The projection Minecraft draws the level with this frame (with view bobbing), from GameRendererMixin. */
    public static final Matrix4f projection = new Matrix4f();

    private WorldRender() {
        // GL sampling of the block atlas per layer: crisp texels between mip levels
        for (int l = 0; l < 4; l++) {
            int o = l * 8;
            samplers[o] = 0x2702;                         // GL_NEAREST_MIPMAP_LINEAR
            samplers[o + 1] = 0x2600;                     // GL_NEAREST
            samplers[o + 2] = samplers[o + 3] = 0x812F;   // GL_CLAMP_TO_EDGE
            samplers[o + 4] = 1000;
            samplers[o + 5] = Float.floatToRawIntBits(-1000f);
            samplers[o + 6] = Float.floatToRawIntBits(1000f);
            samplers[o + 7] = Float.floatToRawIntBits(1f);
        }
    }

    public static void attach(MtlDevice device) {
        device.encoder().addListener(INSTANCE);
        if (Eng.init(device.handle())) Pipeline.apply();
    }

    /** The engine draws the sky this frame (Minecraft's sky pass is skipped). */
    public static boolean drawsSky() { return Pipeline.advanced() && Minecraft.getInstance().level != null; }

    @Override
    public boolean beforePass(MtlEncoder encoder, RenderPassDescriptor d) {
        if (!Pipeline.advanced() || !"Main".equals(d.label().get()) || d.colorAttachments().size() != 1 || d.depthAttachment() == null) return false;
        Minecraft mc = Minecraft.getInstance();
        if (mc.level == null || d.colorAttachments().get(0) == null) return false;
        MtlTextureView color = (MtlTextureView) d.colorAttachments().get(0).textureView();
        MtlTextureView depth = (MtlTextureView) d.depthAttachment().textureView();
        if (color.texture() != mc.gameRenderer.mainRenderTarget().getColorTexture()) return false;
        Terrain.drain();
        Materials.upload();   // again after a resource pack reload (emissive textures as block light)
        LevelRenderState level = mc.gameRenderer.gameRenderState().levelRenderState;
        CameraRenderState cam = level.cameraRenderState;
        if (!cam.initialized) return false;
        MtlTextureView atlas = (MtlTextureView) mc.getTextureManager().getTexture(TextureAtlas.LOCATION_BLOCKS).getTextureView();
        Eng.texture(ATLAS_ID, atlas.texture().handle());
        writeEnv(mc, level, cam);
        updateRainMap(mc.level, cam.pos);
        int count = visibleSections(mc, cam.pos);
        fog[0] = cam.fogData.environmentalStart;
        fog[1] = cam.fogData.environmentalEnd;
        fog[2] = cam.fogData.color.x;
        fog[3] = cam.fogData.color.y;
        fog[4] = cam.fogData.color.z;
        fog[5] = 1f;
        PlayerCapture.submit();         // the first-person player, shadow-only (this sets the frame's geometry)
        EntityDraws.submit();           // Minecraft's entity draws (EntityDraws), drawn by the engine
        long frame = encoder.frame();   // the held-back clears of the main target go first
        long token = Eng.render(frame, color.texture().handle(), depth.texture().handle(), env, ids, offsets, count, depthAB, ATLAS_ID, samplers, fog);
        EntityDraws.rendered(token != 0L);
        if (token == 0L) return false;
        encoder.destroyLater(() -> Eng.frameDone(token));
        return true;
    }

    private int visibleSections(Minecraft mc, Vec3 cam) {
        var visible = mc.levelRenderer.visibleSections();
        int n = 0;
        if (ids.length < visible.size()) {
            ids = new int[visible.size() * 2];
            offsets = new float[visible.size() * 6];
        }
        for (SectionRenderDispatcher.RenderSection s : visible) {
            BlockPos o = s.getRenderOrigin();
            int id = Terrain.id(SectionPos.asLong(o.getX() >> 4, o.getY() >> 4, o.getZ() >> 4));
            if (id < 0) continue;
            ids[n] = id;
            offsets[n * 3] = (float) (o.getX() - cam.x);
            offsets[n * 3 + 1] = (float) (o.getY() - cam.y);
            offsets[n * 3 + 2] = (float) (o.getZ() - cam.z);
            n++;
        }
        return n;
    }

    /** The engine's EnvCmd (commands.h). */
    private void writeEnv(Minecraft mc, LevelRenderState level, CameraRenderState cam) {
        float[] m = new float[16];
        // Minecraft multiplies view bobbing and the hurt shake into the projection (projection =
        // base * bob). The engine wants them in the view, as on 1.8.9: it rebuilds positions from
        // depth along rays through the view space's origin, so a bob in the projection shifts
        // every reconstructed point (shadow and light rays then start inside surfaces, and the
        // RT lighting swims while walking). Same image: base * (bob * view).
        Matrix4f base = new Matrix4f(cam.projectionMatrix);
        Matrix4f view = new Matrix4f(base).invert().mul(projection).mul(cam.viewRotationMatrix);
        view.get(m);
        for (int i = 0; i < 16; i++) env.set(ValueLayout.JAVA_FLOAT, i * 4L, m[i]);
        // The engine draws with a GL projection (depth -1..1, far at +1); Minecraft's is reversed
        // zero-to-one. Both are affine in view z, so clip z maps linearly: zGl = a * z + b * w.
        float near = 0.05f, far = Math.max(cam.depthFar, 1f);
        float a = cam.projectionMatrix.m22(), b = cam.projectionMatrix.m32();
        float ag = -(far + near) / (far - near), bg = -2f * far * near / (far - near);
        float alpha = bg / b, beta = alpha * a - ag;
        depthAB[0] = alpha;
        depthAB[1] = beta;
        Matrix4f p = base;
        p.m02(alpha * p.m02() + beta * p.m03());
        p.m12(alpha * p.m12() + beta * p.m13());
        p.m22(alpha * p.m22() + beta * p.m23());
        p.m32(alpha * p.m32() + beta * p.m33());
        p.get(m);
        for (int i = 0; i < 16; i++) env.set(ValueLayout.JAVA_FLOAT, 64 + i * 4L, m[i]);

        Vec3 pos = cam.pos;
        putPos(128, pos.x);
        putPos(136, pos.y);
        putPos(144, pos.z);
        Level w = mc.level;
        float pt = level.worldPartialTicks;
        var sky = level.skyRenderState;
        if (sky.skyColor != null) metal189.config.RainLook.sky(sky.skyColor.x(), sky.skyColor.y(), sky.skyColor.z());
        float celestial = (float) (sky.sunAngle / (2 * Math.PI));
        celestial -= (float) Math.floor(celestial);
        float rain = w.getRainLevel(pt), thunder = w.getThunderLevel(pt);
        env.set(ValueLayout.JAVA_FLOAT, 152, pt);
        env.set(ValueLayout.JAVA_FLOAT, 156, celestial);
        env.set(ValueLayout.JAVA_FLOAT, 160, sunBrightness(celestial, rain, thunder));
        env.set(ValueLayout.JAVA_FLOAT, 164, sky.starBrightness);
        env.set(ValueLayout.JAVA_FLOAT, 168, sky.skyColor != null ? sky.skyColor.x() : 0.5f);
        env.set(ValueLayout.JAVA_FLOAT, 172, sky.skyColor != null ? sky.skyColor.y() : 0.7f);
        env.set(ValueLayout.JAVA_FLOAT, 176, sky.skyColor != null ? sky.skyColor.z() : 1f);
        env.set(ValueLayout.JAVA_FLOAT, 180, rain);
        env.set(ValueLayout.JAVA_FLOAT, 184, thunder);
        env.set(ValueLayout.JAVA_INT, 188, sky.moonPhase.ordinal());
        int dim = w.dimension() == Level.NETHER ? -1 : w.dimension() == Level.END ? 1 : 0;
        env.set(ValueLayout.JAVA_INT, 192, dim);
        env.set(ValueLayout.JAVA_INT, 196, (int) ((celestial * 24000f + 6000f) % 24000f));
        env.set(ValueLayout.JAVA_FLOAT, 200, (float) ((level.gameTime % 1200000L) + pt) / 20f);
        env.set(ValueLayout.JAVA_INT, 204, cam.fogType == FogType.WATER ? 1 : cam.fogType == FogType.LAVA ? 2 : 0);
        env.set(ValueLayout.JAVA_FLOAT, 208, mc.options.getEffectiveRenderDistance() * 16f);
        env.set(ValueLayout.JAVA_FLOAT, 212, (float) Math.cos(Math.toRadians(cam.yRot)));
        env.set(ValueLayout.JAVA_INT, 216, handLight(mc));
    }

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
        if (h != null) Eng.setRainMap(h);
    }

    private void putPos(long o, double v) {
        int i = (int) Math.floor(v);
        env.set(ValueLayout.JAVA_INT, o, i);
        env.set(ValueLayout.JAVA_FLOAT, o + 4, (float) (v - i));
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
            }
            else if (held.is(Items.LAVA_BUCKET)) level = Math.max(level, 15);
            else if (held.is(Items.BLAZE_ROD)) level = Math.max(level, 10);
            else if (held.is(Items.GLOWSTONE_DUST) || held.is(Items.BLAZE_POWDER)) level = Math.max(level, 8);
        }
        return level;
    }
}
