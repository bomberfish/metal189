package metal189.mc1211.neoforge.flywheel;

import dev.engine_room.flywheel.api.backend.Backend;
import metal189.mc1211.Metal189;
import metal189.mc1211.world.WorldRender;
import net.minecraft.resources.ResourceLocation;

/**
 * Create's moving parts (and anything else drawn through Flywheel) lit by the engine: a Flywheel
 * backend (MetalBackend) that keeps Flywheel's own (instancing) one underneath, and hands the
 * instances to the engine each frame (Capture) instead of letting it draw them with OpenGL. Loaded
 * only with Flywheel installed.
 */
public final class FlywheelSupport {
    private FlywheelSupport() {}

    public static void init() {
        try {
            Backend.REGISTRY.register(ResourceLocation.fromNamespaceAndPath("metal189", "engine"), MetalBackend.INSTANCE);
            WorldRender.geometry = Capture::collect;
            Metal189.LOG.info("metal189: Flywheel backend registered (Create's parts drawn by the engine)");
        } catch (Throwable t) {
            Metal189.LOG.warn("metal189: cannot register the Flywheel backend; Create's parts keep Flywheel's lighting", t);
        }
    }
}
