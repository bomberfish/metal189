package metal189.config;

import java.io.File;
import metal189.backend.Mtl;
import metal189.engine.Eng;
import net.fabricmc.loader.api.FabricLoader;

/** The Fabric mod's side of {@link Config}. */
public final class FabricPlatform implements Config.Platform {
    private static boolean loaded;

    /** Loads the settings once. */
    public static synchronized void load() {
        if (loaded) return;
        loaded = true;
        Config.platform = new FabricPlatform();
        Config.load();
    }

    @Override
    public File file() { return FabricLoader.getInstance().getConfigDir().resolve("metal189.properties").toFile(); }

    @Override
    public boolean rtAccelerated() { return Eng.rtAccelerated(); }

    @Override
    public void log(boolean warning, String message) {
        if (warning) Mtl.LOG.warn(message);
        else Mtl.LOG.info(message);
    }

    @Override
    public void applyInput() {}

    /** 1.8.9-only settings: its render distance cap, leaves culling, input fixes and vanilla overlays; entities are not in the engine yet. */
    private static final java.util.Set<String> UNSUPPORTED = java.util.Set.of("maxRenderDistance", "smartLeaves", "leavesDetailDistance",
        "ctrlClickRightClick", "underwaterOverlay", "rtEntities", "playerShadow", "overlapFrames",
        "trackpadAim", "mouseGrace", "trackpadSensitivity", "mouseSensitivity", "palmRejection", "palmSize", "trackpadSettle",
        "trackpadOneContact", "trackpadJumpLimit", "waterMobsInEngine");

    @Override
    public boolean supports(String key) { return !UNSUPPORTED.contains(key); }
}
