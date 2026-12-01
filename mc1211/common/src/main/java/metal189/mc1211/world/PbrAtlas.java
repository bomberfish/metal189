package metal189.mc1211.world;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import metal189.mc1211.Metal189;
import metal189.mc1211.engine.Natives;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.system.MemoryUtil;

/**
 * LabPBR material atlases, as the other ports build them. When the block atlas is uploaded,
 * every sprite's {@code _n} (normal xy, AO, height) and {@code _s} (smoothness, F0/metal,
 * porosity/SSS, emission) textures are looked up in the resource packs and written to two
 * Metal textures with the block atlas' layout and mip levels, so the terrain shaders sample
 * them with the colour atlas' coordinates. Nothing is built when no pack provides material
 * textures. Also measures each sprite's emissive texels (Materials: emissive textures as light).
 */
public final class PbrAtlas {
    private PbrAtlas() {}

    private static final int NORMAL_ID = 0x40000002, SPECULAR_ID = 0x40000003;   // engine texture ids (block atlas: 0x40000001)
    private static final int FLAT_NORMAL = 0xFFFF8080;   // ABGR (RGBA bytes): R/G 0.5 (flat), B AO 1, A height 1
    private static final int NO_SPECULAR = 0;
    private static final int STRIP = 64;                 // rows per fill upload

    private static boolean active;
    // per sprite, what its emissive texels give: {LabPBR mean emission, r, g, b, SEUS mean
    // emission, r, g, b} (colours linear, emission-weighted); see Materials
    private static final Map<ResourceLocation, float[]> EMISSIVE = new HashMap<>();
    private static int generation;

    public static boolean active() { return active; }

    /** A sprite's emissive texels (see EMISSIVE), or null. */
    public static float[] emissive(ResourceLocation sprite) { return EMISSIVE.get(sprite); }

    /** Changes whenever the materials are built again (resource packs reloaded). */
    public static int generation() { return generation; }

    /** Tail of TextureAtlas.upload for the block atlas. */
    public static void onUpload(SpriteLoader.Preparations prep) {
        try {
            build(prep, Minecraft.getInstance().getResourceManager());
        } catch (Throwable t) {
            Metal189.LOG.warn("metal189: PBR atlas build failed: {}", t.toString());
            release();
        }
    }

    private static void build(SpriteLoader.Preparations prep, ResourceManager rm) {
        release();
        generation++;
        if (!Metal189.ok()) return;
        int w = prep.width(), h = prep.height(), levels = prep.mipLevel() + 1;
        int found = 0;
        for (TextureAtlasSprite sprite : prep.regions().values()) {
            SpriteContents c = sprite.contents();
            ResourceLocation name = c.name();
            NativeImage ni = load(rm, name, "_n"), si = load(rm, name, "_s");
            try {
                if (ni == null && si == null) continue;
                if (found++ == 0) {
                    create(NORMAL_ID, w, h, levels, FLAT_NORMAL);
                    create(SPECULAR_ID, w, h, levels, NO_SPECULAR);
                }
                write(NORMAL_ID, ni, sprite, levels, FLAT_NORMAL);
                write(SPECULAR_ID, si, sprite, levels, NO_SPECULAR);
                if (si != null) emissiveStats(rm, name, c, si);
            } finally {
                if (ni != null) ni.close();
                if (si != null) si.close();
            }
        }
        if (found == 0) return;
        active = true;
        Natives.setPbr(NORMAL_ID, SPECULAR_ID);
        Metal189.LOG.info("metal189: PBR materials for {} sprites ({}x{} atlas, {} levels)", found, w, h, levels);
    }

    private static void release() {
        EMISSIVE.clear();
        if (Metal189.ok()) {
            Natives.setPbr(0, 0);
            Natives.createTexture(NORMAL_ID, 0, 0, 0);
            Natives.createTexture(SPECULAR_ID, 0, 0, 0);
        }
        active = false;
    }

    private static NativeImage load(ResourceManager rm, ResourceLocation sprite, String suffix) {
        ResourceLocation loc = sprite.withPath(p -> "textures/" + p + suffix + ".png");
        Optional<Resource> r = rm.getResource(loc);
        if (r.isEmpty()) return null;
        try (InputStream in = r.get().open()) {
            return NativeImage.read(in);
        } catch (Exception e) {
            Metal189.LOG.warn("metal189: cannot read {}: {}", loc, e.toString());
            return null;
        }
    }

    /** A texture like the block atlas with every level filled with `fill` (ABGR). */
    private static void create(int id, int w, int h, int levels, int fill) {
        Natives.createTexture(id, w, h, levels);
        ByteBuffer strip = MemoryUtil.memAlloc(w * STRIP * 4);
        try {
            for (int i = 0; i < w * STRIP; i++) strip.putInt(i * 4, fill);
            long a = MemoryUtil.memAddress(strip);
            for (int l = 0; l < levels; l++) {
                int lw = Math.max(1, w >> l), lh = Math.max(1, h >> l);
                for (int y = 0; y < lh; y += STRIP) Natives.writeTexture(id, l, 0, y, lw, Math.min(STRIP, lh - y), a, lw * 4);
            }
        } finally {
            MemoryUtil.memFree(strip);
        }
    }

    /** Writes frame 0 of `img` (nearest-scaled to the sprite's size) over the sprite's region, on every level. */
    private static void write(int id, NativeImage img, TextureAtlasSprite sprite, int levels, int fill) {
        SpriteContents c = sprite.contents();
        int sw = c.width(), sh = c.height();
        int[] px = new int[sw * sh];
        if (img == null) java.util.Arrays.fill(px, fill);
        else {
            int iw = img.getWidth();
            int ih = Math.min(img.getHeight(), Math.max(1, iw * sh / Math.max(sw, 1)));   // animation strips: the first frame
            for (int y = 0; y < sh; y++)
                for (int x = 0; x < sw; x++) px[y * sw + x] = img.getPixelRGBA(x * iw / sw, y * ih / sh);
        }
        int ox = sprite.getX(), oy = sprite.getY();
        for (int l = 0; l < levels; l++) {
            int lw = sw >> l, lh = sh >> l;
            if (lw <= 0 || lh <= 0) break;
            if (l > 0) px = downsample(px, sw >> (l - 1), sh >> (l - 1), lw, lh);
            ByteBuffer buf = MemoryUtil.memAlloc(lw * lh * 4);
            try {
                for (int i = 0; i < lw * lh; i++) buf.putInt(i * 4, px[i]);
                Natives.writeTexture(id, l, ox >> l, oy >> l, lw, lh, MemoryUtil.memAddress(buf), lw * 4);
            } finally {
                MemoryUtil.memFree(buf);
            }
        }
    }

    /**
     * How much a sprite glows by its _s texture, in both formats (LabPBR: alpha 1-254, 255
     * none; SEUS: blue), and the colour of what glows: the colour texture's texels weighted by
     * their emission. Frame 0 of animations; texels the colour texture leaves transparent do
     * not count.
     */
    private static void emissiveStats(ResourceManager rm, ResourceLocation name, SpriteContents c, NativeImage spec) {
        NativeImage albedo = load(rm, name, "");
        try {
            int sw = c.width(), sh = c.height();
            int iw = spec.getWidth(), ih = Math.min(spec.getHeight(), Math.max(1, iw * sh / Math.max(sw, 1)));
            int aw = albedo != null ? albedo.getWidth() : 0, ah = albedo != null ? Math.min(albedo.getHeight(), Math.max(1, aw * sh / Math.max(sw, 1))) : 0;
            double[] st = new double[8];
            int texels = 0;
            for (int y = 0; y < ih; y++)
                for (int x = 0; x < iw; x++) {
                    int col = albedo != null ? albedo.getPixelRGBA(x * aw / iw, y * ah / ih) : 0xFFFFFFFF;   // ABGR
                    if ((col >>> 24) < 26) continue;
                    texels++;
                    int sp = spec.getPixelRGBA(x, y);
                    int a = sp >>> 24, b = (sp >> 16) & 255;
                    double lab = a < 255 ? a / 254.0 : 0.0, seus = b / 255.0;
                    double r = lin(col & 255), g = lin((col >> 8) & 255), bl = lin((col >> 16) & 255);
                    st[0] += lab; st[1] += lab * r; st[2] += lab * g; st[3] += lab * bl;
                    st[4] += seus; st[5] += seus * r; st[6] += seus * g; st[7] += seus * bl;
                }
            if (texels == 0 || (st[0] <= 0 && st[4] <= 0)) return;
            float[] out = new float[8];
            for (int k = 0; k < 2; k++) {
                double e = st[k * 4];
                out[k * 4] = (float) (e / texels);
                for (int i = 1; i < 4; i++) out[k * 4 + i] = e > 0 ? (float) (st[k * 4 + i] / e) : 0f;
            }
            EMISSIVE.put(name, out);
        } finally {
            if (albedo != null) albedo.close();
        }
    }

    private static double lin(int c) { return Math.pow(c / 255.0, 2.2); }

    /** 2x2 box filter per channel. */
    private static int[] downsample(int[] src, int w, int h, int nw, int nh) {
        int[] dst = new int[nw * nh];
        for (int y = 0; y < nh; y++)
            for (int x = 0; x < nw; x++) {
                int a = 0, b = 0, g = 0, r = 0;
                for (int dy = 0; dy < 2; dy++)
                    for (int dx = 0; dx < 2; dx++) {
                        int p = src[Math.min(h - 1, y * 2 + dy) * w + Math.min(w - 1, x * 2 + dx)];
                        a += p >>> 24; b += (p >> 16) & 255; g += (p >> 8) & 255; r += p & 255;
                    }
                dst[y * nw + x] = ((a / 4) << 24) | ((b / 4) << 16) | ((g / 4) << 8) | (r / 4);
            }
        return dst;
    }
}
