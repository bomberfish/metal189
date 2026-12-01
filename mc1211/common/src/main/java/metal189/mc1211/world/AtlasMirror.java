package metal189.mc1211.world;

import com.mojang.blaze3d.platform.NativeImage;
import metal189.mc1211.Metal189;
import metal189.mc1211.engine.Natives;
import metal189.mc1211.mixin.NativeImageAccessor;
import net.minecraft.client.renderer.texture.TextureAtlas;

/**
 * The engine's copy of the block atlas, a Metal texture kept equal to Minecraft's OpenGL one:
 * made when the atlas is (re)built (TextureAtlas.upload) and written with everything Minecraft
 * uploads into it, the sprites' first frames and every animation frame after (both go through
 * SpriteContents.upload, while the block atlas is the one uploading: see TextureAtlasMixin).
 */
public final class AtlasMirror {
    private AtlasMirror() {}

    public static final int ATLAS_ID = 0x40000001;   // engine texture id
    private static boolean uploading, ready;
    private static int levels;

    /** The engine has the atlas. */
    public static boolean ready() { return ready; }

    /** An atlas starts uploading (a rebuild, or animation frames). `size`: width, height, mip levels for a rebuild. */
    public static void begin(TextureAtlas atlas, int width, int height, int mipLevels) {
        uploading = Metal189.ok() && TextureAtlas.LOCATION_BLOCKS.equals(atlas.location());
        if (!uploading || width <= 0) return;
        levels = mipLevels;
        Natives.createTexture(ATLAS_ID, width, height, mipLevels);
        ready = true;
    }

    public static void end() { uploading = false; }

    /** SpriteContents.upload: frame (frameX, frameY) of a sprite's images at (x, y), every mip level. */
    public static void upload(int x, int y, int frameX, int frameY, int width, int height, NativeImage[] mips) {
        if (!uploading || !ready) return;
        for (int l = 0; l < mips.length && l < levels; l++) {
            NativeImage img = mips[l];
            int w = width >> l, h = height >> l;
            if (img == null || w <= 0 || h <= 0 || img.format() != NativeImage.Format.RGBA) break;
            long px = ((NativeImageAccessor) (Object) img).metal189$pixels();
            if (px == 0L) break;
            int iw = img.getWidth();
            Natives.writeTexture(ATLAS_ID, l, x >> l, y >> l, w, h, px + ((long) (frameY >> l) * iw + (frameX >> l)) * 4L, iw * 4);
        }
    }
}
