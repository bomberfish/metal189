package metal189.mc1211.world;

import java.nio.ByteBuffer;
import metal189.mc1211.engine.Natives;
import org.lwjgl.system.MemoryUtil;

/**
 * This frame's moving geometry for the engine, from every source (Create's Flywheel instances,
 * mobs in water): camera-relative quads in the engine's format 9001 (32 bytes: position f32x3,
 * colour u8x4, uv f32x2, block and sky light i16x2 0..240, normal i8x3), in draws of one texture
 * each. Sources append between begin and submit (render thread).
 */
public final class Geometry {
    private Geometry() {}

    public static final int STRIDE = 32;
    private static ByteBuffer buf = MemoryUtil.memAlloc(1 << 20);
    private static int vertices;
    private static int[] draws = new int[5 * 64];
    private static int drawCount;

    public static void begin() {
        vertices = 0;
        drawCount = 0;
    }

    /** Vertices written so far (the first of the next draw). */
    public static int vertices() { return vertices; }

    /** The address to write `count` more vertices at (room made for them); then advance. */
    public static long reserve(int count) {
        long need = (long) (vertices + count) * STRIDE;
        if (need > buf.capacity()) buf = MemoryUtil.memRealloc(buf, (int) Math.min(Integer.MAX_VALUE - 8, Math.max(need, (long) buf.capacity() * 2)));
        return MemoryUtil.memAddress(buf) + (long) vertices * STRIDE;
    }

    public static void advance(int count) { vertices += count; }

    /** flags: 1 alpha-tested (cutout). */
    public static void addDraw(int first, int count, int tex, int flags) {
        if (count <= 0) return;
        if ((drawCount + 1) * 5 > draws.length) draws = java.util.Arrays.copyOf(draws, draws.length * 2);
        int o = drawCount++ * 5;
        draws[o] = first;
        draws[o + 1] = count;
        draws[o + 2] = tex;
        draws[o + 3] = flags;
        draws[o + 4] = 0;
    }

    /** One vertex at `a` (from reserve). */
    public static void put(long a, float x, float y, float z, int abgr, float u, float v, int block, int sky, float nx, float ny, float nz) {
        MemoryUtil.memPutFloat(a, x);
        MemoryUtil.memPutFloat(a + 4, y);
        MemoryUtil.memPutFloat(a + 8, z);
        MemoryUtil.memPutInt(a + 12, abgr);
        MemoryUtil.memPutFloat(a + 16, u);
        MemoryUtil.memPutFloat(a + 20, v);
        MemoryUtil.memPutShort(a + 24, (short) Math.min(240, Math.max(0, block)));
        MemoryUtil.memPutShort(a + 26, (short) Math.min(240, Math.max(0, sky)));
        MemoryUtil.memPutByte(a + 28, (byte) Math.round(Math.max(-1f, Math.min(1f, nx)) * 127f));
        MemoryUtil.memPutByte(a + 29, (byte) Math.round(Math.max(-1f, Math.min(1f, ny)) * 127f));
        MemoryUtil.memPutByte(a + 30, (byte) Math.round(Math.max(-1f, Math.min(1f, nz)) * 127f));
        MemoryUtil.memPutByte(a + 31, (byte) 0);
    }

    public static void submit() { Natives.setGeometry(MemoryUtil.memAddress(buf), (long) vertices * STRIDE, draws, drawCount); }

    public static void clear() { Natives.setGeometry(0L, 0L, draws, 0); }
}
