package metal189.config;

import java.io.File;
import metal189.engine.Native;
import net.minecraft.client.Minecraft;

/** The 1.8.9 mod's side of {@link Config}. */
public final class Platform189 implements Config.Platform {
    private File file;

    @Override
    public File file() {
        if (file == null) file = new File(new File(Minecraft.getMinecraft().mcDataDir, "config"), "metal189.properties");
        return file;
    }

    @Override
    public boolean rtAccelerated() { return metal189.world.Pipeline.rtAccelerated(); }

    @Override
    public void log(boolean warning, String message) {
        if (warning) Native.LOG.warn(message);
        else Native.LOG.info(message);
    }

    @Override
    public void applyInput() {
        Native.setOption(5, Config.ctrlClickRightClick ? 1 : 0);
        metal189.terrain.Limits.apply();
    }

    /** 1.8.9 renders at 1x unless -Dmetal189.retina is given (the window exists before the settings load). */
    @Override
    public boolean supports(String key) {
        return !"retina".equals(key) && !"pbrEmissiveLight".equals(key) && !"overlapFrames".equals(key) && !POINTER.contains(key)
            && !"rainStyle".equals(key) && !"rainOpacity".equals(key) && !"waterMobsInEngine".equals(key);
    }

    /** The trackpad and mouse filter (1.21.1 only so far). */
    private static final java.util.Set<String> POINTER = java.util.Set.of("trackpadAim", "mouseGrace", "trackpadSensitivity",
        "mouseSensitivity", "palmRejection", "palmSize", "trackpadSettle", "trackpadOneContact", "trackpadJumpLimit");   // (emissive light: Fabric only so far)
}
