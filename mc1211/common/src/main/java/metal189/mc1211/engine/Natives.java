package metal189.mc1211.engine;

import java.nio.ByteBuffer;

/**
 * The engine hosted next to Minecraft's OpenGL renderer (native/gl/gl_host.mm), over JNI. All
 * calls on the render thread except section uploads' preparation (see Terrain).
 */
public final class Natives {
    private Natives() {}

    public static native boolean init(String metallibPath);
    public static native String deviceName();
    public static native boolean rtSupported();
    public static native boolean rtAccelerated();
    public static native void setEnabled(boolean on);
    /** Overlap Frames: the world drawn while GL composites the previous one (one frame late). */
    public static native void setPipelined(boolean on);
    /** The trackpad and mouse filter's settings (pointer.mm: trackpad aiming, mouse grace ms, trackpad %, mouse %, palm rejection, palm size, settle ms, one contact, jump limit). */
    public static native void pointerConfigure(int[] values);
    /** Whether the game has the pointer this frame (in game, not in a menu): the filter acts only then. */
    public static native void pointerGrabbed(boolean grabbed);
    /** {contacts touching, largest contact now, largest since the last call, trackpad movements ignored} */
    public static native void pointerStatus(float[] out);
    public static native void setFeatures(int features);
    public static native void setParam(int key, int value);
    public static native void setTuning(float[] values);
    /** Direct buffers: materials and emissions (65536 bytes), light colours (65536 * 4). */
    public static native void setTables(ByteBuffer materials, ByteBuffer emissions, ByteBuffer lightColors);
    public static native void sectionUpload(int sid, int layer, long data, long bytes, int vertices, int ox, int oy, int oz);
    public static native void sectionSolid(int sid, long bits, boolean emits, boolean tinted);
    public static native void sectionDelete(int sid);
    /** An RGBA8 Metal texture under an engine texture id; 0x0 forgets it. */
    public static native void createTexture(int id, int width, int height, int levels);
    /** RGBA8 pixels at a native address into a region of one level. */
    public static native void writeTexture(int id, int level, int x, int y, int width, int height, long pixels, int rowBytes);
    public static native void setPbr(int normalTex, int specularTex);
    /** Minecraft's rain heightmap around the camera (metal189.world.RainMap). */
    public static native void setRainMap(short[] heights);
    /**
     * This frame's moving geometry (Create's Flywheel instances): camera-relative quads, 32 bytes
     * per vertex (position f32x3, colour u8x4, uv f32x2, lightmap i16x2 0..240, normal i8x3), and
     * per draw {first vertex, vertex count, texture id, flags (1 alpha test, 2 cull), material id}.
     */
    public static native void setGeometry(long data, long bytes, int[] draws, int drawCount);
    /** Renders the world into the shared surfaces and waits for the GPU; see gl_host.mm. */
    public static native boolean render(ByteBuffer env, int[] ids, float[] offsets, int count, int atlas, int[] samplers, float[] fog,
                                        int width, int height);
    /** Draws the rendered world (colour and depth) into the bound framebuffer. */
    public static native boolean composite();
    public static native void rtRelease();
    /** The last world frame's timings (ms): GPU, CPU encoding, CPU waiting for the GPU. */
    public static native void frameTimes(double[] out);
}
