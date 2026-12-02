package metal189.config;

/**
 * The advanced pipeline's inputs derived from {@link Config}: the feature bits (adv.h ADV_*)
 * and the continuous settings (AdvFrame.tune, 4 floats per group: see the TUNE_ accessors in
 * adv.metal). Shared by both mods so the same settings mean the same thing in each.
 */
public final class Tuning {
    private Tuning() {}

    public static final int SHADOWS = 1, BLOOM = 2, SKY = 4, WATER = 8, SSAO = 16, PCSS = 32, RT_SHADOWS = 64, RT_REFLECTIONS = 128,
            TAA = 256, CLOUDS = 512, VOLUMETRICS = 1024, AUTO_EXPOSURE = 2048, RT_AO = 8192, RT_GI = 16384,
            RT_BLOCK_LIGHT = 1 << 21, RT_SKY_LIGHT = 1 << 22;
    public static final int RT_ANY = RT_SHADOWS | RT_REFLECTIONS | RT_AO | RT_GI | RT_BLOCK_LIGHT | RT_SKY_LIGHT;

    /** Floats in the tuning array (AdvFrame.tune: 24 groups of 4). */
    public static final int TUNING = 96;
    private static final int WATER_FLAG_BIOME_TINT = 1, WATER_FLAG_CALM_INDOORS = 2, WATER_FLAG_RAIN_RIPPLES = 4;

    /** The feature bits for the current settings. */
    public static int features() {
        int f = 0;
        if (Config.shadows) f |= SHADOWS;
        if (Config.bloom) f |= BLOOM;
        if (Config.sky) f |= SKY;
        if (Config.water) f |= WATER;
        if (Config.rtShadows) f |= RT_SHADOWS;
        if (Config.rtReflections && Config.reflections != 0) f |= RT_REFLECTIONS;   // Reflections off: none at all
        if (Config.taa) f |= TAA;
        if (Config.clouds) f |= CLOUDS;
        if (Config.volumetrics) f |= VOLUMETRICS;
        if (Config.autoExposure) f |= AUTO_EXPOSURE;
        if (Config.ssao) f |= SSAO;
        if (Config.rtAmbientOcclusion) f |= RT_AO;
        if (Config.globalIllumination == 2) f |= RT_GI;   // world-space where ray tracing is unavailable
        if (Config.rtBlockLight) f |= RT_BLOCK_LIGHT;
        // sky light comes from the GI rays (with GI off or world-space they bring back the sky alone)
        if (Config.rtSkyLight) f |= RT_SKY_LIGHT | RT_GI;
        return f;
    }

    /** The tuning values for the current settings. */
    public static float[] values() {
        float[] t = new float[TUNING];
        // waves: strength, size, speed, pixelation (steps per block, 0 smooth)
        t[0] = Config.waterWaveStrength / 100f;
        t[1] = Config.waterWaveSize / 100f;
        t[2] = Config.waterWaveSpeed / 100f;
        t[3] = Config.waterWavePixels;
        // surface: reflectance at normal incidence, sun reflection, refraction, foam
        t[4] = Config.waterReflectivity / 100f;
        t[5] = Config.waterSunReflection / 100f;
        t[6] = Config.waterRefraction / 100f;
        t[7] = Config.waterFoam / 100f;
        // water body: the deep-water colour, and absorption derived from it and the clarity.
        // The mean extinction halves the light over the clarity distance; channels the colour
        // keeps are absorbed less (a quarter of the extinction is scattering).
        float[] col = {0.020f * Config.waterColorR / 100f, 0.140f * Config.waterColorG / 100f, 0.220f * Config.waterColorB / 100f};
        float max = Math.max(col[0], Math.max(col[1], col[2]));
        float[] w = new float[3];
        float mean = 0;
        for (int i = 0; i < 3; i++) {
            w[i] = 0.25f - (float) Math.log(Math.max(col[i] / max, 1e-3f));
            mean += w[i] / 3;
        }
        float sigma = (float) Math.log(2) / Math.max(Config.waterClarity, 1);
        for (int i = 0; i < 3; i++) t[8 + i] = 0.75f * sigma * w[i] / mean;
        t[11] = 0.25f * sigma;
        System.arraycopy(col, 0, t, 12, 3);
        t[15] = Config.waterCaustics / 100f;
        // underwater visibility, distortion, flags, foam band width (blocks)
        t[16] = Config.underwaterVisibility;
        t[17] = Config.underwaterDistortion / 100f;
        t[18] = (Config.waterBiomeTint ? WATER_FLAG_BIOME_TINT : 0) | (Config.waterCalmIndoors ? WATER_FLAG_CALM_INDOORS : 0)
                | (Config.waterRainRipples ? WATER_FLAG_RAIN_RIPPLES : 0);
        t[19] = 1.2f * Config.waterFoamWidth / 100f;
        // lighting: foliage translucency, flags (bit 0: plant shadows)
        t[20] = Config.foliageTranslucency / 100f;
        t[21] = Config.plantShadows ? 1 : 0;
        // materials: normal / specular / emission strength, format; parallax depth, steps,
        // distance, PBR enabled
        t[24] = Config.pbrNormalStrength / 100f;
        t[25] = Config.pbrSpecularStrength / 100f;
        t[26] = Config.pbrEmissionStrength / 100f;
        t[27] = Config.pbrFormat;
        t[28] = Config.pom ? Config.pomDepth / 100f : 0f;
        t[29] = 16 << Math.max(0, Math.min(3, Config.pomQuality));
        t[30] = Config.pomDistance;
        t[31] = Config.pbr ? 1 : 0;
        // lighting: sun, sky light, block light brightness, block light warmth; minimum light
        t[32] = Config.sunBrightness / 100f;
        t[33] = Config.skyLightBrightness / 100f;
        t[34] = Config.blockLightBrightness / 100f;
        t[35] = Config.blockLightWarmth / 100f;
        t[36] = Config.minimumLight / 100f;
        // sky: cloud coverage and speed, haze, stars
        t[40] = Config.cloudCoverage / 100f;
        t[41] = Config.cloudSpeed / 100f;
        t[42] = Config.hazeDensity / 100f;
        t[43] = Config.starBrightness / 100f;
        // post: vignette, sharpening, saturation, contrast
        t[44] = Config.vignette / 100f;
        t[45] = Config.sharpening / 100f;
        t[46] = Config.saturation / 100f;
        t[47] = Config.contrast / 100f;
        // reflections: 0 off, 1 screen-space, 2 world-space (voxel volume)
        t[48] = Config.reflections;
        t[49] = Config.roughReflections / 100f;
        t[50] = 1 << Config.roughReflectionQuality;
        t[51] = Config.reflectionStrength / 100f;
        t[52] = Config.specularHighlights / 100f;
        t[53] = Config.reflectionSkyDetails ? 1 : 0;
        t[54] = Config.reflectionDistance;
        t[55] = Config.waterReflectionDistortion / 100f;
        t[56] = Config.rainWetness / 100f;
        t[57] = Config.rainPuddles ? 1 : 0;
        // global illumination: 0 off, 1 world-space, 2 ray-traced; bounce strength; rays per texel
        t[60] = Config.globalIllumination;
        t[61] = Config.globalIlluminationStrength / 100f;
        t[62] = 1 << Config.globalIlluminationQuality;
        t[63] = Config.glassShadows ? 1 : 0;
        t[64] = Config.colouredBlockLight ? 1 : 0;
        // MetalFX upscaling: mode, and the share of the output resolution the scene renders at
        t[65] = Config.upscaling;
        t[66] = Config.renderScale / 100f;
        // ray tracing quality: the sun's angular radius (soft shadows), reflection, AO and GI ray reach
        t[67] = Config.rtShadowSoftness / 100f * (float) Math.toRadians(3.0);
        t[68] = Config.rtReflectionDistance;
        t[69] = Config.rtAoRadius / 10f;
        t[70] = 1 << Config.rtAoRays;
        t[71] = Config.giDistance;
        t[72] = Config.frameInterpolation ? 1 : 0;
        // ray-traced lighting: sky light, block light, block light shadow rays per pixel
        t[73] = Config.rtSkyLight ? 1 : 0;
        t[74] = Config.rtBlockLight ? 1 : 0;
        t[75] = 1 << Config.rtBlockLightRays;
        // style (style.h STYLE_TUNE): sky, sun and moon, clouds, pixel-locked lighting; colour grade
        t[76] = Config.skyStyle;
        t[77] = Config.sunMoonStyle;
        t[78] = Config.cloudStyle;
        t[79] = Config.pixelLighting ? 1 : 0;
        t[80] = Config.colorGrade;
        // more waves (adv.metal WATER_WAVES2): direction (radians), alignment, long and short waves
        t[84] = (float) Math.toRadians(Config.waterWaveDirection);
        t[85] = Config.waterWaveAlignment / 100f;
        t[86] = Config.waterWaveSwell / 100f;
        t[87] = Config.waterWaveRipples / 100f;
        // the vanilla water texture (WATER_TEX): as the water's colour, drawn on the surface, as normals
        t[88] = Config.waterTextureColor / 100f;
        t[89] = Config.waterTextureOpacity / 100f;
        t[90] = Config.waterTextureNormals / 100f;
        t[91] = Config.waterTexturePattern / 100f;
        return t;
    }
}
