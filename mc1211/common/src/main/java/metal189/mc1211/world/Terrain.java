package metal189.mc1211.world;

import com.mojang.blaze3d.vertex.MeshData;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap;
import java.nio.ByteBuffer;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import metal189.mc1211.Metal189;
import metal189.mc1211.engine.Natives;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.core.SectionPos;
import org.lwjgl.system.MemoryUtil;

/**
 * The engine's copy of the terrain. Minecraft compiles sections on worker threads; as each
 * compile finishes its meshes are copied here, in the engine's block vertex format (28 bytes:
 * 1.21.1's vertices without their normal), the block state of every vertex stamped into the
 * high bytes of its lightmap shorts, translucent quads in their sorted order, and queued; the
 * render thread hands them to the engine before it draws. Sections are known to the engine by
 * small ids, one per section position.
 */
public final class Terrain {
    private Terrain() {}

    private static final int STRIDE = 28;   // the engine's block vertex: position, colour, uv, lightmap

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

    /** Capturing at all: the engine runs. */
    public static boolean enabled() { return Metal189.ok(); }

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

    /** A block (or fluid, as its legacy block) is about to be meshed in this thread's compile. */
    public static void block(net.minecraft.world.level.block.state.BlockState state, net.minecraft.world.level.BlockGetter level,
                             net.minecraft.core.BlockPos pos) {
        if (COMPILE.get() == null) return;
        net.minecraft.world.level.block.Block b = state.getBlock();
        boolean tinted = b instanceof net.minecraft.world.level.block.StainedGlassBlock || b instanceof net.minecraft.world.level.block.StainedGlassPaneBlock
            || b == net.minecraft.world.level.block.Blocks.ICE || b == net.minecraft.world.level.block.Blocks.SLIME_BLOCK
            || b == net.minecraft.world.level.block.Blocks.HONEY_BLOCK || b == net.minecraft.world.level.block.Blocks.NETHER_PORTAL
            || (b instanceof net.minecraft.world.level.block.HalfTransparentBlock && b != net.minecraft.world.level.block.Blocks.GLASS);
        boolean solid = level != null && state.isSolidRender(level, pos);
        block(net.minecraft.world.level.block.Block.getId(state), pos.getX(), pos.getY(), pos.getZ(), solid, state.getLightEmission() > 0, tinted);
    }

    public static void blockDone() { STATE.get()[0] = -1; }

    /** A compile on this thread failed: nothing is captured. */
    public static void abortCompile() {
        COMPILE.remove();
        STATE.get()[0] = -1;
        MeshStates.take();
    }

    /** The state of the vertex being started (BufferBuilder.beginVertex), -1 outside section compiles. */
    public static int currentState() { return COMPILE.get() != null ? STATE.get()[0] : -1; }

    /** A section compile finished: copies its meshes for the engine. `states`: per mesh, the block state of each vertex. */
    public static void endCompile(SectionPos pos, Map<RenderType, MeshData> layers, Map<MeshData, int[]> states) {
        Compile c = COMPILE.get();
        COMPILE.remove();
        STATE.get()[0] = -1;
        if (c == null) return;
        int[] counts = new int[4];
        long[] data = new long[4];
        for (Map.Entry<RenderType, MeshData> e : layers.entrySet()) {
            int layer = engineLayer(e.getKey());
            MeshData mesh = e.getValue();
            if (layer < 0 || data[layer] != 0L) continue;
            int vertices = mesh.drawState().vertexCount();
            if (vertices == 0 || vertices % 4 != 0) continue;
            int srcStride = mesh.drawState().format().getVertexSize();
            if (srcStride < STRIDE) continue;
            long copy = MemoryUtil.nmemAlloc((long) vertices * STRIDE);
            long srcAddr = MemoryUtil.memAddress(mesh.vertexBuffer());
            ByteBuffer index = layer == 3 ? mesh.indexBuffer() : null;
            int quads = vertices / 4;
            boolean sorted = index != null && index.remaining() >= quads * 6 * 2;
            boolean ints = sorted && index.remaining() >= quads * 6 * 4 && mesh.drawState().indexType().bytes == 4;
            long ia = sorted ? MemoryUtil.memAddress(index) : 0L;
            int[] st = states.get(mesh);
            for (int v = 0; v < vertices; v++) {
                // translucent quads as sorted: quad q of the copy is the one the index buffer draws q-th
                int src = v;
                if (sorted) {
                    int q = v / 4;
                    int first = ints ? MemoryUtil.memGetInt(ia + q * 6L * 4) : Short.toUnsignedInt(MemoryUtil.memGetShort(ia + q * 6L * 2));
                    src = Math.min(first / 4, quads - 1) * 4 + (v & 3);
                }
                long a = copy + (long) v * STRIDE;
                MemoryUtil.memCopy(srcAddr + (long) src * srcStride, a, STRIDE);
                int s = st != null && src < st.length ? st[src] : -1;
                if (s >= 0) {   // the block state in the lightmap shorts' high bytes (adv.metal reads it there)
                    MemoryUtil.memPutByte(a + 25, (byte) s);
                    MemoryUtil.memPutByte(a + 27, (byte) (s >>> 8));
                }
            }
            counts[layer] = vertices;
            data[layer] = copy;
        }
        QUEUE.add(new Upload(pos.asLong(), counts, data, c.solid, c.emits, c.tinted));
    }

    /** The engine's layer: 0 solid, 1 cutout (mipmapped), 2 cutout, 3 translucent (and tripwire); -1 none. */
    private static int engineLayer(RenderType t) {
        if (t == RenderType.solid()) return 0;
        if (t == RenderType.cutoutMipped()) return 1;
        if (t == RenderType.cutout()) return 2;
        if (t == RenderType.translucent() || t == RenderType.tripwire()) return 3;
        return -1;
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

    /** The positions of the sections the engine has (render thread). */
    public static it.unimi.dsi.fastutil.longs.LongSet positions() { return IDS.keySet(); }

    public static void drain() {
        Job j;
        while ((j = QUEUE.poll()) != null) {
            switch (j) {
                case Upload u -> upload(u);
                case Delete d -> delete(d.pos());
                case Clear c -> {
                    for (int id : IDS.values()) Natives.sectionDelete(id);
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
                Natives.sectionUpload(id, l, u.layerData()[l], (long) u.layerVertices()[l] * STRIDE, u.layerVertices()[l], ox, oy, oz);
            }
            long bits = MemoryUtil.nmemAlloc(512);
            for (int i = 0; i < 128; i++) MemoryUtil.memPutInt(bits + i * 4L, u.solid()[i]);
            Natives.sectionSolid(id, bits, u.emits(), u.tinted());
            MemoryUtil.nmemFree(bits);
        } finally {
            for (long d : u.layerData()) if (d != 0L) MemoryUtil.nmemFree(d);
        }
    }

    private static void delete(long pos) {
        int id = IDS.remove(pos);
        if (id < 0) return;
        Natives.sectionDelete(id);
        FREE.add(id);
    }
}
