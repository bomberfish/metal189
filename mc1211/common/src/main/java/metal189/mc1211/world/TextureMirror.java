package metal189.mc1211.world;

import com.mojang.blaze3d.platform.GlStateManager;
import java.nio.ByteBuffer;
import java.util.HashMap;
import java.util.Map;
import metal189.mc1211.engine.Natives;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.ResourceLocation;
import org.lwjgl.opengl.GL11;
import org.lwjgl.opengl.GL12;
import org.lwjgl.system.MemoryUtil;

/**
 * Engine texture ids for Minecraft textures the engine draws moving geometry with: the block
 * atlas is AtlasMirror's; any other (an entity texture on a Flywheel model) is read back from
 * OpenGL once (level 0) into a Metal texture of its own, and kept until resources reload.
 */
public final class TextureMirror {
    private TextureMirror() {}

    private static final Map<ResourceLocation, Integer> IDS = new HashMap<>();
    private static int next = 0x41000000;

    /** The engine texture id for `loc`, or 0 when it cannot be had. Render thread. */
    public static int id(ResourceLocation loc) {
        if (TextureAtlas.LOCATION_BLOCKS.equals(loc)) return AtlasMirror.ATLAS_ID;
        Integer known = IDS.get(loc);
        if (known != null) return known;
        int id = mirror(loc, next) ? next++ : 0;
        IDS.put(loc, id);
        return id;
    }

    private static final Map<Integer, ResourceLocation> FIXED = new HashMap<>();

    /** `loc` under an engine texture id the engine knows (the glint textures); whether it is there. Render thread. */
    public static boolean fixed(int id, ResourceLocation loc) {
        if (loc.equals(FIXED.get(id))) return true;
        if (!mirror(loc, id)) return false;
        FIXED.put(id, loc);
        return true;
    }

    /** Reads `loc` back from OpenGL (level 0) into engine texture `id`; whether it could. */
    private static boolean mirror(ResourceLocation loc, int id) {
        boolean ok = false;
        AbstractTexture t = Minecraft.getInstance().getTextureManager().getTexture(loc);
        int gl = t.getId();
        if (gl > 0) {
            GlStateManager._bindTexture(gl);
            int w = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_WIDTH);
            int h = GL11.glGetTexLevelParameteri(GL11.GL_TEXTURE_2D, 0, GL11.GL_TEXTURE_HEIGHT);
            if (w > 0 && h > 0 && (long) w * h <= 8192L * 8192L) {
                ByteBuffer px = MemoryUtil.memAlloc(w * h * 4);
                try {
                    GL11.glPixelStorei(GL11.GL_PACK_ALIGNMENT, 4);
                    GL11.glGetTexImage(GL11.GL_TEXTURE_2D, 0, GL12.GL_RGBA, GL11.GL_UNSIGNED_BYTE, px);
                    Natives.createTexture(id, w, h, 1);
                    Natives.writeTexture(id, 0, 0, 0, w, h, MemoryUtil.memAddress(px), w * 4);
                    ok = true;
                } finally {
                    MemoryUtil.memFree(px);
                }
            }
        }
        return ok;
    }

    /** Resources reloaded: textures are read again when next needed. */
    public static void clear() {
        for (int id : IDS.values()) if (id != 0) Natives.createTexture(id, 0, 0, 0);
        IDS.clear();
        FIXED.clear();
    }
}
