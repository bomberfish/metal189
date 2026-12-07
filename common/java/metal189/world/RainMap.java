package metal189.world;

import java.util.Arrays;

/**
 * Minecraft's rain heightmap around the camera, for the engine (advanced.h advancedSetRainMap):
 * where rain falls, so that wet ground, puddles and ripples on water stop under a roof of glass or
 * leaves, as the rain does (sky light alone shines through those). 16 x 16 chunks, each kept in the
 * slot of its chunk coordinates mod 16. Every frame, slots that hold another chunk than the one the
 * camera's square wants there are read, and a few more are read again (for blocks placed and broken).
 */
public final class RainMap {
    /** A level's chunks. */
    public interface Source {
        /**
         * Writes chunk (cx, cz)'s MOTION_BLOCKING heights (the height rain falls to: the block above
         * the highest that blocks it) to out[z * 16 + x], or returns false where it is not loaded.
         */
        boolean heights(int cx, int cz, int[] out);
    }

    private static final int CHUNKS = 16, SIZE = CHUNKS * 16, REREAD_PER_FRAME = 16;
    private static final short UNKNOWN = Short.MIN_VALUE;   // advanced.h kRainUnknown
    private static final long NONE = Long.MIN_VALUE;

    private final short[] heights = new short[SIZE * SIZE];
    private final long[] held = new long[CHUNKS * CHUNKS];   // the chunk each slot holds
    private final int[] column = new int[256];
    private Object level;
    private int reread;
    private boolean changed;

    public RainMap() {
        clear();
    }

    private void clear() {
        Arrays.fill(this.heights, UNKNOWN);
        Arrays.fill(this.held, NONE);
        this.changed = true;
    }

    /**
     * Brings the map up to date around block column (x, z) of `level`; returns the heights (column
     * (x, z) at [(z & 255) * 256 + (x & 255)]) when they changed since the last call, else null.
     */
    public short[] update(Object level, int x, int z, Source source) {
        if (level != this.level) {
            this.level = level;
            clear();
        }
        int cx0 = (x >> 4) - CHUNKS / 2, cz0 = (z >> 4) - CHUNKS / 2;
        for (int dz = 0; dz < CHUNKS; dz++)
            for (int dx = 0; dx < CHUNKS; dx++) {
                int cx = cx0 + dx, cz = cz0 + dz;
                if (this.held[slot(cx, cz)] != key(cx, cz)) read(cx, cz, source);
            }
        for (int n = 0; n < REREAD_PER_FRAME; n++) {
            int s = this.reread++ & (CHUNKS * CHUNKS - 1);
            // the camera's square's chunk in slot s
            int cx = cx0 + Math.floorMod((s & 15) - cx0, CHUNKS), cz = cz0 + Math.floorMod((s >> 4) - cz0, CHUNKS);
            read(cx, cz, source);
        }
        if (!this.changed) return null;
        this.changed = false;
        return this.heights;
    }

    private void read(int cx, int cz, Source source) {
        this.held[slot(cx, cz)] = key(cx, cz);
        boolean loaded = source.heights(cx, cz, this.column);
        int base = (cz & 15) * 16 * SIZE + (cx & 15) * 16;
        for (int z = 0; z < 16; z++)
            for (int x = 0; x < 16; x++) {
                short h = loaded ? (short) Math.max(-32767, Math.min(32767, this.column[z * 16 + x])) : UNKNOWN;
                int i = base + z * SIZE + x;
                if (this.heights[i] != h) {
                    this.heights[i] = h;
                    this.changed = true;
                }
            }
    }

    private static int slot(int cx, int cz) {
        return (cz & 15) * 16 + (cx & 15);
    }

    private static long key(int cx, int cz) {
        return ((long) cx << 32) | (cz & 0xFFFFFFFFL);
    }
}
