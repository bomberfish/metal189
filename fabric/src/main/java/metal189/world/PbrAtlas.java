package metal189.world;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.api.textures.GpuTexture;
import java.io.InputStream;
import java.nio.ByteBuffer;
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

    public static boolean active() { return normal != null; }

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
