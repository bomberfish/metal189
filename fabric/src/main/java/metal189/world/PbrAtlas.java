package metal189.world;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import metal189.backend.Mtl;
import metal189.backend.MtlTexture;
import metal189.engine.Eng;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SpriteContents;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.lwjgl.system.MemoryUtil;

/**
 * LabPBR material atlases, as the 1.8.9 mod builds them. When the block atlas is uploaded,
 * every sprite's {@code _n} (normal xy, AO, height) and {@code _s} (smoothness, F0/metal,
 * porosity/SSS, emission) textures are looked up in the resource packs and written to two
 * textures with the block atlas' layout and mip levels, so the terrain shaders sample them with
 * the colour atlas' coordinates. Nothing is built when no pack provides material textures.
 */
public final class PbrAtlas {
    private PbrAtlas() {}

    private static final int NORMAL_ID = 0x40000002, SPECULAR_ID = 0x40000003;   // engine texture ids (WorldRender: atlas 0x40000001)
    private static final int FLAT_NORMAL = 0xFFFF8080;   // ABGR: R/G 0.5 (flat), B AO 1, A height 1
    private static final int NO_SPECULAR = 0;
    private static final int STRIP = 64;                 // rows per fill upload

    private static GpuTexture normal, specular;
    // per sprite, what its emissive texels give: {LabPBR mean emission, r, g, b, SEUS mean
    // emission, r, g, b} (colours linear, emission-weighted); see Materials
    private static final Map<Identifier, float[]> EMISSIVE = new HashMap<>();
    private static int generation;

    public static boolean active() { return normal != null; }

    /** A sprite's emissive texels (see EMISSIVE), or null. */
    public static float[] emissive(Identifier sprite) { return EMISSIVE.get(sprite); }

    /** Changes whenever the materials are built again (resource packs reloaded). */
    public static int generation() { return generation; }

    /** Tail of TextureAtlas.upload for the block atlas. */
    public static void onUpload(SpriteLoader.Preparations prep) {
        try {
            build(prep, Minecraft.getInstance().getResourceManager());
        } catch (Throwable t) {
            Mtl.LOG.warn("metal189: PBR atlas build failed: {}", t.toString());
            release();
        }
    }

    private static void build(SpriteLoader.Preparations prep, ResourceManager rm) {
        release();
        generation++;
        if (!Eng.ok()) return;
        int w = prep.width(), h = prep.height(), levels = prep.mipLevel() + 1;
        GpuDevice dev = RenderSystem.getDevice();
        CommandEncoder enc = dev.createCommandEncoder();
        GpuTexture n = null, s = null;
        int found = 0;
        for (TextureAtlasSprite sprite : prep.regions().values()) {
            SpriteContents c = sprite.contents();
            Identifier name = c.name();
            NativeImage ni = load(rm, name, "_n"), si = load(rm, name, "_s");
            try {
                if (ni == null && si == null) continue;
                if (found++ == 0) {
                    n = create(dev, enc, "metal189 PBR normals", w, h, levels, FLAT_NORMAL);
                    s = create(dev, enc, "metal189 PBR specular", w, h, levels, NO_SPECULAR);
                }
                write(enc, n, ni, sprite, levels, FLAT_NORMAL);
                write(enc, s, si, sprite, levels, NO_SPECULAR);
                if (si != null) emissiveStats(rm, name, c, si);
            } finally {
                if (ni != null) ni.close();
                if (si != null) si.close();
            }
        }
        if (found == 0) return;
        normal = n;
        specular = s;
        Eng.texture(NORMAL_ID, ((MtlTexture) n).handle());
        Eng.texture(SPECULAR_ID, ((MtlTexture) s).handle());
        Eng.setPbr(NORMAL_ID, SPECULAR_ID);
        Mtl.LOG.info("metal189: PBR materials for {} sprites ({}x{} atlas, {} levels)", found, w, h, levels);
    }

    private static void release() {
        EMISSIVE.clear();
        if (Eng.ok()) {
            Eng.setPbr(0, 0);
            Eng.texture(NORMAL_ID, 0L);
            Eng.texture(SPECULAR_ID, 0L);
        }
        if (normal != null) normal.close();
        if (specular != null) specular.close();
        normal = specular = null;
    }

    private static NativeImage load(ResourceManager rm, Identifier sprite, String suffix) {
        Identifier loc = sprite.withPath(p -> "textures/" + p + suffix + ".png");
        Optional<Resource> r = rm.getResource(loc);
        if (r.isEmpty()) return null;
        try (InputStream in = r.get().open()) {
            return NativeImage.read(in);
        } catch (Exception e) {
            Mtl.LOG.warn("metal189: cannot read {}: {}", loc, e.toString());
            return null;
        }
    }

    /** A texture like the block atlas with every level filled with `fill` (ABGR). */
    private static GpuTexture create(GpuDevice dev, CommandEncoder enc, String label, int w, int h, int levels, int fill) {
        GpuTexture t = dev.createTexture(() -> label, GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_TEXTURE_BINDING, GpuFormat.RGBA8_UNORM,
            w, h, 1, levels);
        ByteBuffer strip = MemoryUtil.memAlloc(w * STRIP * 4);
        try {
            for (int i = 0; i < w * STRIP; i++) strip.putInt(i * 4, fill);
            for (int l = 0; l < levels; l++) {
                int lw = Math.max(1, w >> l), lh = Math.max(1, h >> l);
                for (int y = 0; y < lh; y += STRIP) enc.writeToTexture(t, strip, l, 0, 0, y, lw, Math.min(STRIP, lh - y));
            }
        } finally {
            MemoryUtil.memFree(strip);
        }
        return t;
    }

    /**
     * Writes frame 0 of `img` (nearest-scaled to the sprite's size) over the sprite's region,
     * its padding included (edge texels repeated, as the colour atlas does), on every level.
     */
    private static void write(CommandEncoder enc, GpuTexture t, NativeImage img, TextureAtlasSprite sprite, int levels, int fill) {
        SpriteContents c = sprite.contents();
        int sw = c.width(), sh = c.height();
        int pad = (int) Math.round(sprite.getU0() * t.getWidth(0)) - sprite.getX();
        int pw = sw + 2 * pad, ph = sh + 2 * pad;
        int[] px = new int[pw * ph];
        if (img == null) java.util.Arrays.fill(px, fill);
        else {
            int iw = img.getWidth();
            int ih = Math.min(img.getHeight(), Math.max(1, iw * sh / Math.max(sw, 1)));   // animation strips: the first frame
            for (int y = 0; y < ph; y++) {
                int sy = Math.clamp(y - pad, 0, sh - 1) * ih / sh;
                for (int x = 0; x < pw; x++) {
                    int sx = Math.clamp(x - pad, 0, sw - 1) * iw / sw;
                    px[y * pw + x] = abgr(img.getPixel(sx, sy));
                }
            }
        }
        int ox = sprite.getX(), oy = sprite.getY();
        for (int l = 0; l < levels; l++) {
            int lw = pw >> l, lh = ph >> l;
            if (lw <= 0 || lh <= 0) break;
            if (l > 0) px = downsample(px, pw >> (l - 1), ph >> (l - 1), lw, lh);
            ByteBuffer buf = MemoryUtil.memAlloc(lw * lh * 4);
            try {
                for (int i = 0; i < lw * lh; i++) buf.putInt(i * 4, px[i]);
                enc.writeToTexture(t, buf, l, 0, ox >> l, oy >> l, lw, lh);
            } finally {
                MemoryUtil.memFree(buf);
            }
        }
    }

    /**
     * How much a sprite glows by its _s texture, in both formats (LabPBR: alpha 1-254, 255
     * none; SEUS: blue), and the colour of what glows: the colour texture's texels weighted
     * by their emission. Frame 0 of animations; texels the colour texture leaves transparent
     * do not count.
     */
    private static void emissiveStats(ResourceManager rm, Identifier name, SpriteContents c, NativeImage spec) {
        NativeImage albedo = load(rm, name, "");
        try {
            int sw = c.width(), sh = c.height();
            int iw = spec.getWidth(), ih = Math.min(spec.getHeight(), Math.max(1, iw * sh / Math.max(sw, 1)));
            int aw = albedo != null ? albedo.getWidth() : 0, ah = albedo != null ? Math.min(albedo.getHeight(), Math.max(1, aw * sh / Math.max(sw, 1))) : 0;
            double[] st = new double[8];
            int texels = 0;
            for (int y = 0; y < ih; y++)
                for (int x = 0; x < iw; x++) {
                    int col = albedo != null ? albedo.getPixel(x * aw / iw, y * ah / ih) : 0xFFFFFFFF;
                    if ((col >>> 24) < 26) continue;
                    texels++;
                    int sp = spec.getPixel(x, y);
                    int a = sp >>> 24, b = sp & 255;
                    double lab = a < 255 ? a / 254.0 : 0.0, seus = b / 255.0;
                    double r = lin((col >> 16) & 255), g = lin((col >> 8) & 255), bl = lin(col & 255);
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

    private static int abgr(int argb) {
        return (argb & 0xFF00FF00) | ((argb >> 16) & 0xFF) | ((argb & 0xFF) << 16);
    }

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
