package metal189.mc1211.neoforge.flywheel;

import dev.engine_room.flywheel.api.backend.Backend;
import dev.engine_room.flywheel.api.backend.Engine;
import metal189.mc1211.Metal189;
import net.minecraft.world.level.LevelAccessor;

/**
 * metal189's Flywheel backend: chosen by default (above Flywheel's own priorities) while the
 * engine runs. Its engines wrap the best of Flywheel's other backends, which keeps the instances
 * and draws them whenever the engine does not (shaders off).
 */
final class MetalBackend implements Backend {
    static final MetalBackend INSTANCE = new MetalBackend();

    private MetalBackend() {}

    /** Flywheel's best other backend for this machine (instancing on macOS's OpenGL 4.1). */
    static Backend delegate() {
        Backend best = null;
        for (Backend b : Backend.REGISTRY.getAll()) {
            if (b == INSTANCE || !b.isSupported()) continue;
            if (best == null || b.priority() > best.priority()) best = b;
        }
        return best;
    }

    @Override
    public Engine createEngine(LevelAccessor level) { return new MetalEngine(delegate().createEngine(level)); }

    @Override
    public int priority() { return 2000; }

    @Override
    public boolean isSupported() { return Metal189.ok() && delegate() != null; }
}
