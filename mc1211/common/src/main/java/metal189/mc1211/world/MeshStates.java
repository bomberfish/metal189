package metal189.mc1211.world;

import com.mojang.blaze3d.vertex.MeshData;
import java.util.IdentityHashMap;
import java.util.Map;

/** Per section compile (per thread): the block state of each vertex of the meshes built so far. */
public final class MeshStates {
    private MeshStates() {}

    private static final ThreadLocal<Map<MeshData, int[]>> MAP = ThreadLocal.withInitial(IdentityHashMap::new);

    public static void put(MeshData mesh, int[] states) { MAP.get().put(mesh, states); }

    /** This thread's meshes and their states (and forgets them). */
    public static Map<MeshData, int[]> take() {
        Map<MeshData, int[]> m = MAP.get();
        MAP.set(new IdentityHashMap<>());
        return m;
    }
}
