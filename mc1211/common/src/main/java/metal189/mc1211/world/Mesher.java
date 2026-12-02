package metal189.mc1211.world;

import com.mojang.blaze3d.vertex.VertexSorting;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import metal189.mc1211.Metal189;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.RenderChunkRegion;
import net.minecraft.client.renderer.chunk.RenderRegionCache;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;

/**
 * The engine's own terrain meshing. Minecraft's chunk renderer may not run at all (Sodium,
 * Embeddium and the like replace it), so metal189 meshes sections itself: with vanilla's section
 * compiler (block models, fluids, connected textures through NeoForge's model data, modded
 * blocks), on its own worker threads, for the sections around the camera that are missing or
 * were changed (block and light updates: ClientLevelMixin). The meshes go to the engine through
 * Terrain, which stamps each vertex with its block state on the way (the loaders'
 * SectionCompilerMixin, BufferBuilderMixin).
 */
public final class Mesher {
    private Mesher() {}

    private static final int WORKERS = Math.max(1, Math.min(4, Runtime.getRuntime().availableProcessors() / 3));
    private static final int MAX_IN_FLIGHT = WORKERS * 3;
    private static final ThreadLocal<SectionBufferBuilderPack> PACK = ThreadLocal.withInitial(SectionBufferBuilderPack::new);

    private static ExecutorService pool;
    private static SectionCompiler compiler;
    private static ClientLevel level;
    // render thread only
    private static final LongOpenHashSet BUILT = new LongOpenHashSet();      // meshed (or found empty) since the last change
    private static final LongOpenHashSet DIRTY = new LongOpenHashSet();      // changed: mesh again
    private static final LongOpenHashSet IN_FLIGHT = new LongOpenHashSet();  // being meshed
    private static final ConcurrentLinkedQueue<Long> FINISHED = new ConcurrentLinkedQueue<>();
    private static int frame;
    private static boolean warned;

    /** A new level, reloaded resources or the engine switched on: everything is meshed again. */
    public static void reset() {
        statReset++;
        BUILT.clear();
        DIRTY.clear();
        Terrain.clear();
    }

    /** ClientLevel.setSectionDirtyWithNeighbors: the section and its 26 neighbours changed (light updates too). */
    // -Dmetal189.profile: what is meshed (first time, again after a change) and why it changed
    public static int statNew, statAgain, statDirtyNeighbours, statDirtyBlock, statUnloaded, statFar, statReset;

    public static String stats() {
        String s = String.format("meshed %d new, %d again; dirtied %d by section (light/neighbours), %d by block; forgotten: %d unloaded, %d far; %d resets",
            statNew, statAgain, statDirtyNeighbours, statDirtyBlock, statUnloaded, statFar, statReset);
        statNew = statAgain = statDirtyNeighbours = statDirtyBlock = statUnloaded = statFar = statReset = 0;
        return s;
    }

    public static void dirtyWithNeighbors(int x, int y, int z) {
        statDirtyNeighbours++;
        for (int dx = -1; dx <= 1; dx++)
            for (int dy = -1; dy <= 1; dy++)
                for (int dz = -1; dz <= 1; dz++) dirty(SectionPos.asLong(x + dx, y + dy, z + dz));
    }

    /** A block changed: its section, and the neighbouring ones it touches. */
    public static void dirtyBlock(BlockPos p) {
        statDirtyBlock++;
        int x = p.getX(), y = p.getY(), z = p.getZ();
        for (int dx = -1; dx <= 1; dx++)
            for (int dy = -1; dy <= 1; dy++)
                for (int dz = -1; dz <= 1; dz++)
                    dirty(SectionPos.asLong(SectionPos.blockToSectionCoord(x + dx), SectionPos.blockToSectionCoord(y + dy),
                        SectionPos.blockToSectionCoord(z + dz)));
    }

    private static void dirty(long pos) {
        if (BUILT.contains(pos) || IN_FLIGHT.contains(pos)) DIRTY.add(pos);
    }

    /** ClientLevel.unload: the chunk's sections are gone. */
    public static void unloadChunk(ChunkPos c) {
        ClientLevel lvl = level;
        if (lvl == null) return;
        for (int sy = lvl.getMinSection(); sy < lvl.getMaxSection(); sy++) {
            if (BUILT.contains(SectionPos.asLong(c.x, sy, c.z))) statUnloaded++;
            forget(SectionPos.asLong(c.x, sy, c.z));
        }
    }

    private static void forget(long pos) {
        BUILT.remove(pos);
        DIRTY.remove(pos);
        Terrain.moved(pos);
    }

    /** Each frame, before the engine draws (render thread): starts meshing what is missing or changed, nearest first. */
    public static void update(Minecraft mc, Vec3 cam) {
        if (!Metal189.ok()) return;
        if (pool == null) {
            AtomicInteger n = new AtomicInteger();
            pool = Executors.newFixedThreadPool(WORKERS, r -> {
                Thread t = new Thread(r, "metal189 mesher " + n.incrementAndGet());
                t.setDaemon(true);
                t.setPriority(Thread.NORM_PRIORITY - 1);
                return t;
            });
        }
        if (compiler == null) compiler = new SectionCompiler(mc.getBlockRenderer(), mc.getBlockEntityRenderDispatcher());
        Long done;
        while ((done = FINISHED.poll()) != null) IN_FLIGHT.remove(done.longValue());
        ClientLevel lvl = mc.level;
        if (lvl != level) {
            level = lvl;
            reset();
        }
        if (lvl == null) return;
        int r = mc.options.getEffectiveRenderDistance();
        int cx = SectionPos.blockToSectionCoord(cam.x), cy = SectionPos.blockToSectionCoord(cam.y), cz = SectionPos.blockToSectionCoord(cam.z);
        if (++frame % 30 == 0) {
            // sections out of range are dropped (they come back when the camera does)
            LongOpenHashSet far = new LongOpenHashSet();
            for (long p : BUILT) {
                if (Math.max(Math.abs(SectionPos.x(p) - cx), Math.abs(SectionPos.z(p) - cz)) > r + 1) far.add(p);
            }
            statFar += far.size();
            for (long p : far) forget(p);
        }
        int budget = MAX_IN_FLIGHT - IN_FLIGHT.size();
        if (budget <= 0) return;
        RenderRegionCache cache = new RenderRegionCache();
        int minY = lvl.getMinSection(), maxY = lvl.getMaxSection();
        // nearest rings of chunk columns first; in each column, the sections nearest the camera's height first
        for (int d = 0; d <= r && budget > 0; d++) {
            for (int x = cx - d; x <= cx + d && budget > 0; x++) {
                for (int z = cz - d; z <= cz + d && budget > 0; z++) {
                    if (Math.max(Math.abs(x - cx), Math.abs(z - cz)) != d) continue;
                    if (!columnReady(lvl, x, z)) continue;
                    int span = 2 * (maxY - minY + Math.abs(cy - Math.clamp(cy, minY, maxY - 1)));
                    for (int k = 0; k <= span && budget > 0; k++) {
                        int y = cy + ((k & 1) == 0 ? k / 2 : -(k + 1) / 2);   // cy, cy - 1, cy + 1, cy - 2, ...
                        if (y < minY || y >= maxY) continue;
                        long pos = SectionPos.asLong(x, y, z);
                        if (IN_FLIGHT.contains(pos) || (BUILT.contains(pos) && !DIRTY.contains(pos))) continue;
                        budget--;
                        start(lvl, cache, pos, cam);
                    }
                }
            }
        }
    }

    /** The column and its eight neighbours are loaded (meshes at the edge of loaded terrain would show their sides). */
    private static boolean columnReady(ClientLevel lvl, int x, int z) {
        for (int dx = -1; dx <= 1; dx++)
            for (int dz = -1; dz <= 1; dz++) if (!lvl.getChunkSource().hasChunk(x + dx, z + dz)) return false;
        return true;
    }

    private static void start(ClientLevel lvl, RenderRegionCache cache, long pos, Vec3 cam) {
        if (BUILT.add(pos)) statNew++;
        else statAgain++;
        DIRTY.remove(pos);
        SectionPos sp = SectionPos.of(pos);
        RenderChunkRegion region = cache.createRegion(lvl, sp);
        if (region == null) {   // empty here and around: nothing to draw
            Terrain.moved(pos);
            return;
        }
        BlockPos o = sp.origin();
        VertexSorting sorting = VertexSorting.byDistance((float) (cam.x - o.getX()), (float) (cam.y - o.getY()), (float) (cam.z - o.getZ()));
        IN_FLIGHT.add(pos);
        pool.execute(() -> {
            try {
                SectionBufferBuilderPack pack = PACK.get();
                pack.clearAll();
                Terrain.beginCompile();
                SectionCompiler.Results results = compiler.compile(sp, region, sorting, pack);
                try {
                    Terrain.endCompile(sp, results.renderedLayers, MeshStates.take());
                } finally {
                    results.release();
                }
            } catch (Throwable t) {
                Terrain.abortCompile();
                if (!warned) {
                    warned = true;
                    Metal189.LOG.warn("metal189: meshing section {} failed", sp, t);
                }
            } finally {
                FINISHED.add(pos);
            }
        });
    }
}
