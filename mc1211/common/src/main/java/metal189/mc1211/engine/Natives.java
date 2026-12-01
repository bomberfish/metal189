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
    /** Renders the world into the shared surfaces and waits for the GPU; see gl_host.mm. */
    public static native boolean render(ByteBuffer env, int[] ids, float[] offsets, int count, int atlas, int[] samplers, float[] fog,
                                        int width, int height);
    /** Draws the rendered world (colour and depth) into the bound framebuffer. */
    public static native boolean composite();
    public static native void rtRelease();
}
