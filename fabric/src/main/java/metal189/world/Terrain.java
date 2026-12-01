package metal189.world;

import com.mojang.blaze3d.vertex.MeshData;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import metal189.engine.Eng;
import net.minecraft.client.renderer.chunk.ChunkSectionLayer;
import net.minecraft.core.SectionPos;
import org.lwjgl.system.MemoryUtil;

/**
 * The engine's copy of the terrain. Minecraft compiles sections on worker threads; as each
 * compile finishes its meshes are copied here (the block state of every vertex stamped into the
 * high bytes of its lightmap shorts, translucent quads in their sorted order) and queued; the
 * render thread hands them to the engine before it draws. Sections are known to the engine by
 * small ids, one per section position.
 */
public final class Terrain {
    private Terrain() {}

    private static final int STRIDE = 28;   // DefaultVertexFormat.BLOCK

    /** The block state being meshed on this thread (-1: not in a section compile). */
    private static final ThreadLocal<int[]> STATE = ThreadLocal.withInitial(() -> new int[] {-1});
    /** Per section compile on this thread: opaque cubes, light sources, tinted translucents. */
    private static final ThreadLocal<Compile> COMPILE = new ThreadLocal<>();

    private static final class Compile {
        final int[] solid = new int[128];
        boolean emits, tinted;
    }

    private sealed interface Job permits Upload, Delete, Clear {}

    private record Upload(long pos, int[] layerVertices, long[] layerData, int[] solid, boolean emits, boolean tinted) implements Job {}

    private record Delete(long pos) implements Job {}

    private record Clear() implements Job {}

    private static final ConcurrentLinkedQueue<Job> QUEUE = new ConcurrentLinkedQueue<>();
    private static final Long2IntOpenHashMap IDS = new Long2IntOpenHashMap();
    private static final IntArrayList FREE = new IntArrayList();
    private static int nextId = 0;
    static {
        IDS.defaultReturnValue(-1);
    }

    /** Capturing at all: the Metal backend runs the engine. */
    public static boolean enabled() { return Eng.ok(); }

    // ---- called from the section compiler (worker threads) ----

    public static void beginCompile() {
        if (!enabled()) return;
        COMPILE.set(new Compile());
    }

    public static boolean compiling() { return COMPILE.get() != null; }

    /** The next vertices belong to this block state (Block.getId). */
    public static void block(int stateId, int x, int y, int z, boolean solid, boolean emits, boolean tinted) {
        Compile c = COMPILE.get();
        if (c == null) return;
        STATE.get()[0] = stateId;
        if (solid) {
            int bit = (y & 15) << 8 | (z & 15) << 4 | (x & 15);
            c.solid[bit >>> 5] |= 1 << (bit & 31);
        }
        c.emits |= emits;
        c.tinted |= tinted;
    }

    public static void blockDone() { STATE.get()[0] = -1; }

    /** The state of the vertex being started (BufferBuilder.beginVertex), -1 outside section compiles. */
    public static int currentState() { return COMPILE.get() != null ? STATE.get()[0] : -1; }

    /** A section compile finished: copies its meshes for the engine. `states`: per mesh, the block state of each vertex. */
    public static void endCompile(SectionPos pos, Map<ChunkSectionLayer, MeshData> layers, Map<MeshData, int[]> states) {
        Compile c = COMPILE.get();
        COMPILE.remove();
        STATE.get()[0] = -1;
        if (c == null) return;
        int[] counts = new int[4];
        long[] data = new long[4];
        for (Map.Entry<ChunkSectionLayer, MeshData> e : layers.entrySet()) {
            int layer = engineLayer(e.getKey());
            MeshData mesh = e.getValue();
            int vertices = mesh.drawState().vertexCount();
            if (vertices == 0 || vertices % 4 != 0) continue;
            long copy = MemoryUtil.nmemAlloc((long) vertices * STRIDE);
            ByteBuffer src = mesh.vertexBuffer();
            long srcAddr = MemoryUtil.memAddress(src);
            ByteBuffer index = layer == 3 ? mesh.indexBuffer() : null;
            int quads = vertices / 4;
            if (index != null && index.remaining() >= quads * 6 * 2) {
                // translucent quads as sorted: quad q of the copy is the one the index buffer draws q-th
                boolean ints = index.remaining() >= quads * 6 * 4 && mesh.drawState().indexType().bytes == 4;
                long ia = MemoryUtil.memAddress(index);
                for (int q = 0; q < quads; q++) {
                    int first = ints ? MemoryUtil.memGetInt(ia + q * 6L * 4) : Short.toUnsignedInt(MemoryUtil.memGetShort(ia + q * 6L * 2));
                    int sq = Math.min(first / 4, quads - 1);
                    MemoryUtil.memCopy(srcAddr + (long) sq * 4 * STRIDE, copy + (long) q * 4 * STRIDE, 4L * STRIDE);
                }
                stamp(copy, vertices, states.get(mesh), index, ints, quads);
            } else {
                MemoryUtil.memCopy(srcAddr, copy, (long) vertices * STRIDE);
                stamp(copy, vertices, states.get(mesh), null, false, quads);
            }
            counts[layer] = vertices;
            data[layer] = copy;
        }
        QUEUE.add(new Upload(pos.asLong(), counts, data, c.solid, c.emits, c.tinted));
    }

    /** The block state of each vertex into the high bytes of its lightmap shorts (adv.metal reads it there). */
    private static void stamp(long verts, int count, int[] states, ByteBuffer sortedIndex, boolean ints, int quads) {
        if (states == null) return;
        long ia = sortedIndex != null ? MemoryUtil.memAddress(sortedIndex) : 0L;
        for (int v = 0; v < count; v++) {
            int srcVertex = v;
            if (ia != 0L) {
                int q = v / 4;
                int first = ints ? MemoryUtil.memGetInt(ia + q * 6L * 4) : Short.toUnsignedInt(MemoryUtil.memGetShort(ia + q * 6L * 2));
                srcVertex = Math.min(first / 4, quads - 1) * 4 + (v & 3);
            }
            int s = srcVertex < states.length ? states[srcVertex] : -1;
            if (s < 0) continue;
            long a = verts + (long) v * STRIDE;
            MemoryUtil.memPutByte(a + 25, (byte) s);
            MemoryUtil.memPutByte(a + 27, (byte) (s >>> 8));
        }
    }

    private static int engineLayer(ChunkSectionLayer l) {
        return switch (l) {
            case SOLID -> 0;
            case CUTOUT -> 1;
            case TRANSLUCENT -> 3;
        };
    }

    /** A section slot moved away from `pos` (its terrain there is gone). */
    public static void moved(long pos) {
        if (enabled()) QUEUE.add(new Delete(pos));
    }

    /** Everything is rebuilt (new level, reloaded resources). */
    public static void clear() {
        if (enabled()) QUEUE.add(new Clear());
    }

    // ---- render thread ----

    /** The engine id of the section at `pos`, or -1. */
    public static int id(long pos) { return IDS.get(pos); }

    public static void drain() {
        Job j;
        while ((j = QUEUE.poll()) != null) {
            switch (j) {
                case Upload u -> upload(u);
                case Delete d -> delete(d.pos());
                case Clear c -> {
                    for (int id : IDS.values()) Eng.sectionDelete(id);
                    IDS.clear();
                    FREE.clear();
                    nextId = 0;
                }
            }
        }
    }

    private static void upload(Upload u) {
        try {
            boolean any = false;
            for (int c : u.layerVertices()) any |= c > 0;
            int id = IDS.get(u.pos());
            if (!any) {
                if (id >= 0) delete(u.pos());
                return;
            }
            if (id < 0) {
                id = FREE.isEmpty() ? nextId++ : FREE.removeInt(FREE.size() - 1);
                IDS.put(u.pos(), id);
            }
            int ox = SectionPos.sectionToBlockCoord(SectionPos.x(u.pos()));
            int oy = SectionPos.sectionToBlockCoord(SectionPos.y(u.pos()));
            int oz = SectionPos.sectionToBlockCoord(SectionPos.z(u.pos()));
            for (int l = 0; l < 4; l++) {
                Eng.sectionUpload(id, l, u.layerData()[l], (long) u.layerVertices()[l] * STRIDE, u.layerVertices()[l], ox, oy, oz);
            }
            long bits = MemoryUtil.nmemAlloc(512);
            for (int i = 0; i < 128; i++) MemoryUtil.memPutInt(bits + i * 4L, u.solid()[i]);
            Eng.sectionSolid(id, bits, u.emits(), u.tinted());
            MemoryUtil.nmemFree(bits);
        } finally {
            for (long d : u.layerData()) if (d != 0L) MemoryUtil.nmemFree(d);
        }
    }

    private static void delete(long pos) {
        int id = IDS.remove(pos);
        if (id < 0) return;
        Eng.sectionDelete(id);
        FREE.add(id);
    }
}
