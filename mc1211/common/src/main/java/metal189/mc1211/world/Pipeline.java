package metal189.mc1211.world;

import metal189.config.Config;
import metal189.config.Tuning;
import metal189.mc1211.Metal189;
import metal189.mc1211.engine.Natives;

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

    public static boolean rtAccelerated() { return (Metal189.ok() && Natives.rtAccelerated()); }

    public static boolean rtSupported() { return (Metal189.ok() && Natives.rtSupported()); }

    public static void toggle() {
        Config.shaders = !Config.shaders;
        Config.save();
        apply();
    }

    /** After the engine starts and whenever settings change. */
    public static void apply() {
        if (!Metal189.ok()) {
            advanced = false;
            return;
        }
        boolean want = SHADERS_OVERRIDE != null ? Boolean.parseBoolean(SHADERS_OVERRIDE) : Config.shaders;
        features = FEATURES_OVERRIDE != null ? FEATURES_OVERRIDE : Tuning.features();
        // (the material tables are built by WorldRender before it draws: they need the block models)
        Natives.setParam(OPT_SHADOW_RES, Config.shadowResolution);
        Natives.setParam(OPT_SHADOW_DIST, Config.shadowDistance);
        Natives.setParam(OPT_EXPOSURE, Config.exposure);
        Natives.setParam(OPT_BLOOM, Config.bloomStrength);
        Natives.setParam(OPT_WAVING, Config.waving ? 1 : 0);
        Natives.setParam(OPT_RT_ENTITIES, Config.rtEntities ? 1 : 0);
        boolean rtOn = want && (features & Tuning.RT_ANY) != 0;
        if (rtWasOn && !rtOn) Natives.setParam(OPT_RT_RELEASE, 1);   // frees the acceleration structures
        rtWasOn = rtOn;
        Natives.setTuning(Tuning.values());
        Natives.setFeatures(features);
        Natives.setPipelined(Config.overlapFrames);
        Natives.pointerConfigure(new int[] {Config.trackpadAim, Config.mouseGrace * 100, Config.trackpadSensitivity, Config.mouseSensitivity,
            Config.palmRejection ? 1 : 0, Config.palmSize, Config.trackpadSettle, Config.trackpadOneContact ? 1 : 0, Config.trackpadJumpLimit});
        Natives.setEnabled(want);
        if (want != advanced) Metal189.LOG.info("metal189: advanced pipeline {}", want ? "on" : "off");
        advanced = want;
    }
}
