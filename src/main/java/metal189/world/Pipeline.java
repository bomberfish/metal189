package metal189.world;

import metal189.config.Config;
import metal189.config.Tuning;
import metal189.engine.Native;

/**
 * Switch between the vanilla-exact renderer and the advanced pipeline, and the
 * advanced pipeline's options. User settings come from {@link Config}; the
 * metal189.shaders / metal189.shaderFeatures system properties override them (tests).
 */
public final class Pipeline {
    private Pipeline() {}

    public static final int RT_SHADOWS = Tuning.RT_SHADOWS, RT_REFLECTIONS = Tuning.RT_REFLECTIONS, RT_AO = Tuning.RT_AO,
            RT_GI = Tuning.RT_GI, RT_BLOCK_LIGHT = Tuning.RT_BLOCK_LIGHT, RT_SKY_LIGHT = Tuning.RT_SKY_LIGHT;

    private static final String SHADERS_OVERRIDE = System.getProperty("metal189.shaders");
    private static final Integer FEATURES_OVERRIDE = Integer.getInteger("metal189.shaderFeatures");
    // native option keys (frame_exec.mm setOption)
    private static final int OPT_SHADOW_RES = 10, OPT_SHADOW_DIST = 11, OPT_EXPOSURE = 12, OPT_BLOOM = 13, OPT_RT_RELEASE = 14,
            OPT_WAVING = 15, OPT_RT_ENTITIES = 16;

    private static boolean advanced;
    private static int features;
    private static boolean applied;
    private static boolean rtWasOn;

    public static boolean advanced() { return advanced; }

    public static boolean rtSupported() { return Native.rtSupported(); }

    public static boolean rtAccelerated() { return Native.rtAccelerated(); }

    public static void toggle() {
        Config.shaders = !advanced;
        Config.save();
        apply();
    }

    /** Called when a world starts rendering (block registry and textures are ready) and after settings change. */
    public static void apply() {
        advanced = SHADERS_OVERRIDE != null ? Boolean.parseBoolean(SHADERS_OVERRIDE) : Config.shaders;
        if (FEATURES_OVERRIDE != null) {
            features = FEATURES_OVERRIDE;
        } else {
            features = Tuning.features();
        }
        if (advanced) Materials.upload();
        Native.setOption(OPT_SHADOW_RES, Config.shadowResolution);
        Native.setOption(OPT_SHADOW_DIST, Config.shadowDistance);
        Native.setOption(OPT_EXPOSURE, Config.exposure);
        Native.setOption(OPT_BLOOM, Config.bloomStrength);
        Native.setOption(OPT_WAVING, Config.waving ? 1 : 0);
        Native.setOption(OPT_RT_ENTITIES, Config.rtEntities ? 1 : 0);
        boolean rtOn = advanced && (features & (RT_SHADOWS | RT_REFLECTIONS | RT_AO | RT_GI | RT_BLOCK_LIGHT | RT_SKY_LIGHT)) != 0;
        if (rtWasOn && !rtOn) Native.setOption(OPT_RT_RELEASE, 1); // free acceleration structures
        rtWasOn = rtOn;
        pushTuning();
        Native.advSetFeatures(features);
        Native.advSetEnabled(advanced);
        applied = true;
    }

    // Continuous settings for the shaders (adv.metal WATER_* / fr.tune), 4 floats per group.
    private static final int TUNING = 96;
    private static long tuning;

    private static void pushTuning() {
        if (tuning == 0) tuning = metal189.engine.Mem.malloc(TUNING * 4);
        float[] t = Tuning.values();
        for (int i = 0; i < TUNING; i++) metal189.engine.Mem.putFloat(tuning + i * 4L, t[i]);
        Native.advSetTuning(tuning, TUNING);
    }

    public static void ensureApplied() { if (!applied) apply(); }
}
