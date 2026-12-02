package metal189.world;

import metal189.backend.Mtl;
import metal189.config.Config;
import metal189.config.Tuning;
import metal189.engine.Eng;

/**
 * Switches between Minecraft's own rendering and the advanced pipeline, and passes the
 * pipeline's settings to the engine. The same settings as the 1.8.9 mod (common/java);
 * -Dmetal189.shaders and -Dmetal189.shaderFeatures override them (tests).
 */
public final class Pipeline {
    private Pipeline() {}

    private static final String SHADERS_OVERRIDE = System.getProperty("metal189.shaders");
    private static final Integer FEATURES_OVERRIDE = Integer.getInteger("metal189.shaderFeatures");
    // engine parameters (advanced.h advancedSetParam)
    private static final int OPT_SHADOW_RES = 10, OPT_SHADOW_DIST = 11, OPT_EXPOSURE = 12, OPT_BLOOM = 13, OPT_RT_RELEASE = 14,
            OPT_WAVING = 15, OPT_RT_ENTITIES = 16;

    private static boolean advanced, rtWasOn;
    private static int features;

    /** The advanced pipeline renders the world. */
    public static boolean advanced() { return advanced; }

    public static int features() { return features; }

    public static boolean rtAccelerated() { return Eng.rtAccelerated(); }

    public static boolean rtSupported() { return Eng.rtSupported(); }

    public static void toggle() {
        Config.shaders = !Config.shaders;
        Config.save();
        apply();
    }

    /** After the engine starts and whenever settings change. */
    public static void apply() {
        if (!Eng.ok()) {
            advanced = false;
            return;
        }
        boolean want = SHADERS_OVERRIDE != null ? Boolean.parseBoolean(SHADERS_OVERRIDE) : Config.shaders;
        features = FEATURES_OVERRIDE != null ? FEATURES_OVERRIDE : Tuning.features();
        if (want) Materials.upload();
        Eng.setParam(OPT_SHADOW_RES, Config.shadowResolution);
        Eng.setParam(OPT_SHADOW_DIST, Config.shadowDistance);
        Eng.setParam(OPT_EXPOSURE, Config.exposure);
        Eng.setParam(OPT_BLOOM, Config.bloomStrength);
        Eng.setParam(OPT_WAVING, Config.waving ? 1 : 0);
        Eng.setParam(OPT_RT_ENTITIES, Config.rtEntities ? 1 : 0);
        boolean rtOn = want && (features & Tuning.RT_ANY) != 0;
        if (rtWasOn && !rtOn) Eng.setParam(OPT_RT_RELEASE, 1);   // frees the acceleration structures
        rtWasOn = rtOn;
        Eng.setTuning(Tuning.values());
        Eng.setFeatures(features);
        Eng.pointerConfigure(new int[] {Config.trackpadAim, Config.mouseGrace * 100, Config.trackpadSensitivity, Config.mouseSensitivity,
            Config.palmRejection ? 1 : 0, Config.palmSize, Config.trackpadSettle, Config.trackpadOneContact ? 1 : 0, Config.trackpadJumpLimit});
        Eng.setEnabled(want);
        if (want != advanced) Mtl.LOG.info("metal189: advanced pipeline {}", want ? "on" : "off");
        advanced = want;
    }
}
