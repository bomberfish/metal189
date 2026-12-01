package metal189.mc1211;

import java.io.File;
import java.nio.file.Path;
import java.util.Set;
import metal189.config.Config;
import metal189.mc1211.engine.Natives;

/** The settings' platform on 1.21.1: the file in the config directory, options this port has. */
public final class Platform1211 implements Config.Platform {
    private final File file;

    Platform1211(Path file) { this.file = file.toFile(); }

    // the 1.8.9 mod's own (render distance and leaves limits, input, overlay), and what this port
    // does not have yet (ray-traced entities, the player's shadow, Retina Resolution)
    private static final Set<String> UNSUPPORTED = Set.of("maxRenderDistance", "smartLeaves", "leavesDetailDistance",
        "ctrlClickRightClick", "underwaterOverlay", "rtEntities", "playerShadow", "retina");

    @Override
    public File file() { return this.file; }

    @Override
    public boolean rtAccelerated() { return Metal189.ok() && Natives.rtAccelerated(); }

    @Override
    public void log(boolean warning, String message) {
        if (warning) Metal189.LOG.warn(message);
        else Metal189.LOG.info(message);
    }

    @Override
    public void applyInput() {}

    @Override
    public boolean supports(String key) { return !UNSUPPORTED.contains(key); }
}
