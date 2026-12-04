package metal189.config;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Every user setting: its menu page, kind and range. Values live in the {@link Config}
 * static fields of the same name (booleans or ints); this table drives loading, saving,
 * validation and the settings screens. Names and tooltips come from the language file
 * ({@code metal189.opt.<key>} and {@code metal189.opt.<key>.desc}).
 */
public final class Options {
    private Options() {}

    public enum Kind { TOGGLE, SLIDER, CHOICE }

    /** Enabled only with shaders on / with hardware ray tracing. */
    public static final int NEEDS_SHADERS = 1, NEEDS_RT = 2;

    /** Settings pages after the main page, in menu order. */
    public static final String[] PAGES = {"style", "detail", "lighting", "materials", "water", "sky", "post", "rt", "metalfx", "input"};

    public static final class Opt {
        public final String key, page;
        public final Kind kind;
        public final int min, max, step;   // SLIDER
        public final int[] choices;        // CHOICE: allowed values
        public final boolean named;        // CHOICE: values have names (metal189.opt.<key>.<value>)
        public final String unit;          // shown after numeric values
        public final int needs;
        public final int def;
        private final Field field;

        Opt(String key, String page, Kind kind, int min, int max, int step, int[] choices, boolean named, String unit, int needs) {
            this.key = key;
            this.page = page;
            this.kind = kind;
            this.min = min;
            this.max = max;
            this.step = step;
            this.choices = choices;
            this.named = named;
            this.unit = unit;
            this.needs = needs;
            try {
                field = Config.class.getField(key);
            } catch (NoSuchFieldException e) {
                throw new IllegalStateException("metal189: no Config." + key, e);
            }
            def = get();
        }

        public int get() {
            try {
                return field.getType() == boolean.class ? (field.getBoolean(null) ? 1 : 0) : field.getInt(null);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        public void set(int v) {
            v = sanitize(v);
            try {
                if (field.getType() == boolean.class) field.setBoolean(null, v != 0);
                else field.setInt(null, v);
            } catch (IllegalAccessException e) {
                throw new IllegalStateException(e);
            }
        }

        public int sanitize(int v) {
            switch (kind) {
                case TOGGLE: return v != 0 ? 1 : 0;
                case SLIDER:
                    v = Math.max(min, Math.min(max, v));
                    return step > 1 ? Math.min(max, min + Math.round((v - min) / (float) step) * step) : v;
                default: return Config.pick(v, choices);
            }
        }

        /** Next value for a button press (toggles flip, choices advance and wrap). */
        public void cycle(boolean backwards) {
            if (kind == Kind.TOGGLE) {
                set(get() ^ 1);
                return;
            }
            if (kind != Kind.CHOICE) return;
            int v = get(), n = choices.length;
            for (int i = 0; i < n; i++)
                if (choices[i] == v) {
                    set(choices[(i + (backwards ? n - 1 : 1)) % n]);
                    return;
                }
            set(choices[0]);
        }

        public boolean isBoolean() { return field.getType() == boolean.class; }

        /** Value from a properties file (booleans as true/false, numbers as integers). */
        public void parse(String s) {
            s = s.trim();
            if (isBoolean()) set(Boolean.parseBoolean(s) ? 1 : 0);
            else {
                try {
                    set(Integer.parseInt(s));
                } catch (NumberFormatException ignored) {
                }
            }
        }

        public String format() { return isBoolean() ? Boolean.toString(get() != 0) : Integer.toString(get()); }
    }

    private static final List<Opt> ALL = new ArrayList<Opt>();

    /**
     * Quality profiles: values for the performance-relevant options (others are left alone).
     * HW: on only with hardware-accelerated ray tracing (M3 and later). High is the default.
     */
    public static final String[] PROFILES = {"low", "medium", "high", "ultra"};
    public static final int DEFAULT_PROFILE = 2;
    // HW: on (1) only with hardware ray tracing. LOW_REFL: reflections on Low, world-space (2)
    // with hardware ray tracing and screen-space (1) without; from Medium up hardware ray
    // tracing reflects with RT and the others world-space. GI: global illumination on Ultra,
    // ray-traced (2) with hardware ray tracing, world-space (1) without.
    private static final int HW = -1, LOW_REFL = -2, GI = -3;
    private static final String[] PROFILE_KEYS = {"shadows", "shadowResolution", "shadowDistance", "ssao", "volumetrics",
            "clouds", "taa", "pom", "pomQuality", "waterFoam", "reflections", "roughReflectionQuality", "rtShadows",
            "rtReflections", "rtAmbientOcclusion", "globalIllumination", "rtEntities"};
    private static final int[][] PROFILE_VALUES = {
        {1, 2048, 64, 0, 0, 0, 1, 0, 0, 0, LOW_REFL, 0, 0, 0, 0, 0, 0},
        {1, 2048, 96, 1, 0, 1, 1, 1, 0, 0, 2, 0, 0, HW, 0, 0, 0},
        {1, 4096, 112, 1, 1, 1, 1, 1, 1, 0, 2, 0, 0, HW, 0, 0, HW},
        {1, 8192, 160, 1, 1, 1, 1, 1, 2, 0, 2, 1, HW, HW, HW, GI, HW},
    };

    private static int profileValue(int p, int i, boolean hwRt) {
        int v = PROFILE_VALUES[p][i];
        if (v == HW) return hwRt ? 1 : 0;
        if (v == LOW_REFL) return hwRt ? 2 : 1;
        if (v == GI) return hwRt ? 2 : 1;
        return v;
    }

    public static void applyProfile(int p, boolean hwRt) {
        for (int i = 0; i < PROFILE_KEYS.length; i++) get(PROFILE_KEYS[i]).set(profileValue(p, i, hwRt));
    }

    /** The profile the current settings match, or -1 (custom). */
    public static int currentProfile(boolean hwRt) {
        for (int p = 0; p < PROFILES.length; p++) {
            boolean match = true;
            for (int i = 0; i < PROFILE_KEYS.length && match; i++) match = get(PROFILE_KEYS[i]).get() == profileValue(p, i, hwRt);
            if (match) return p;
        }
        return -1;
    }

    /** An option's default: options in the profiles default to the High profile's value. */
    public static int defaultValue(Opt o, boolean hwRt) {
        for (int i = 0; i < PROFILE_KEYS.length; i++)
            if (PROFILE_KEYS[i].equals(o.key)) return profileValue(DEFAULT_PROFILE, i, hwRt);
        return o.def;
    }

    /**
     * Ray-traced lighting levels: Off, Partial (sun shadows, AO and GI ray traced) and Full
     * (block and sky light too: no lightmap left in direct lighting).
     */
    private static final String[] RT_LIGHTING_KEYS = {"rtShadows", "rtAmbientOcclusion", "globalIllumination", "rtBlockLight", "rtSkyLight"};
    private static final int[][] RT_LIGHTING_VALUES = {{0, 0, 0, 0, 0}, {1, 1, 2, 0, 0}, {1, 1, 2, 1, 1}};

    public static void applyRtLighting(int level) {
        for (int i = 0; i < RT_LIGHTING_KEYS.length; i++) get(RT_LIGHTING_KEYS[i]).set(RT_LIGHTING_VALUES[level][i]);
        // one GI ray per pixel (temporal accumulation smooths it; four cost about twice the rest)
        if (level > 0) get("globalIlluminationQuality").set(0);
        Config.rtLighting = level;
    }

    /** The level the current settings match, or -1 (custom). */
    public static int rtLightingLevel() {
        for (int l = 0; l < RT_LIGHTING_VALUES.length; l++) {
            boolean match = true;
            for (int i = 0; i < RT_LIGHTING_KEYS.length && match; i++) match = get(RT_LIGHTING_KEYS[i]).get() == RT_LIGHTING_VALUES[l][i];
            if (match) return l;
        }
        return -1;
    }

    /**
     * Styles: looks made of the Style page's options and a few haze, bloom, light colour and
     * grading values. Realistic is the default; Stylized has a painted sky, vibrant colours and
     * pixel-locked lighting; Vivid a square sun, blocky clouds, textured water, thick haze and soft
     * colours.
     */
    private static final String[] STYLE_KEYS = {"skyStyle", "sunMoonStyle", "cloudStyle", "pixelLighting", "colorGrade", "waterStyle",
            "hazeDensity", "bloomStrength", "blockLightWarmth", "cloudCoverage", "saturation", "contrast"};
    private static final int[][] STYLE_VALUES = {
        {0, 0, 0, 0, 0, 0, 100, 100, 100, 100, 100, 100},
        {1, 0, 0, 1, 1, 1, 60, 80, 120, 110, 105, 105},
        {0, 1, 1, 0, 2, 4, 180, 160, 100, 100, 110, 100},
    };

    public static void applyStyle(int style) {
        for (int i = 0; i < STYLE_KEYS.length; i++) {
            Opt o = get(STYLE_KEYS[i]);
            o.set(STYLE_VALUES[style][i]);
            if (isPreset(o.key)) applyPreset(o);   // Water Style: its own options
        }
        Config.style = style;
    }

    /** The style the current settings match, or -1 (custom). */
    public static int styleLevel() {
        for (int l = 0; l < STYLE_VALUES.length; l++) {
            boolean match = true;
            for (int i = 0; i < STYLE_KEYS.length && match; i++) {
                String k = STYLE_KEYS[i];
                match = (isPreset(k) ? presetLevel(k) : get(k).get()) == STYLE_VALUES[l][i];
            }
            if (match) return l;
        }
        return -1;
    }

    /**
     * Water styles: presets over the wave and vanilla texture options. Smooth Waves is the
     * default; Pixel Waves steps them per texel; Vanilla Texture is still water coloured by
     * the vanilla texture; Flat is still and clear; Textured Waves shapes the surface from the
     * animated vanilla texture's pattern over gentle waves.
     */
    private static final String[] WATER_STYLE_KEYS = {"waterWaveStrength", "waterWavePixels", "waterTextureColor", "waterTextureOpacity",
            "waterTextureNormals", "waterTexturePattern"};
    private static final int[][] WATER_STYLE_VALUES = {
        {100, 0, 0, 0, 0, 0},
        {100, 16, 0, 0, 0, 0},
        {0, 0, 40, 0, 0, 100},
        {0, 0, 0, 0, 0, 0},
        {35, 0, 30, 0, 100, 100},
        {100, 16, 0, 0, 0, 100},
    };

    public static void applyWaterStyle(int style) {
        style = Math.max(0, Math.min(WATER_STYLE_VALUES.length - 1, style));
        for (int i = 0; i < WATER_STYLE_KEYS.length; i++) get(WATER_STYLE_KEYS[i]).set(WATER_STYLE_VALUES[style][i]);
        Config.waterStyle = style;
    }

    /** The water style the current settings match, or -1 (custom). */
    public static int waterStyleLevel() {
        for (int l = 0; l < WATER_STYLE_VALUES.length; l++) {
            boolean match = true;
            for (int i = 0; i < WATER_STYLE_KEYS.length && match; i++) match = get(WATER_STYLE_KEYS[i]).get() == WATER_STYLE_VALUES[l][i];
            if (match) return l;
        }
        return -1;
    }

    /** Preset options (Style, Water Style, Ray-Traced Lighting) set others and show the level those add up to. */
    public static boolean isPreset(String key) { return "style".equals(key) || "waterStyle".equals(key) || "rtLighting".equals(key); }

    /** The level a preset option's settings add up to, or -1 (custom). */
    public static int presetLevel(String key) {
        if ("style".equals(key)) return styleLevel();
        if ("waterStyle".equals(key)) return waterStyleLevel();
        return rtLightingLevel();
    }

    /** Applies a preset option's current value to the options it sets. */
    public static void applyPreset(Opt o) {
        if ("style".equals(o.key)) applyStyle(o.get());
        else if ("waterStyle".equals(o.key)) applyWaterStyle(o.get());
        else if ("rtLighting".equals(o.key)) applyRtLighting(o.get());
    }

    public static List<Opt> all() { return Collections.unmodifiableList(ALL); }

    public static List<Opt> page(String page) {
        List<Opt> r = new ArrayList<Opt>();
        for (Opt o : ALL) if (o.page.equals(page)) r.add(o);
        return r;
    }

    public static Opt get(String key) {
        for (Opt o : ALL) if (o.key.equals(key)) return o;
        return null;
    }

    private static void toggle(String page, String key, int needs) {
        ALL.add(new Opt(key, page, Kind.TOGGLE, 0, 1, 1, null, false, "", needs));
    }

    private static void slider(String page, String key, int needs, int min, int max, int step, String unit) {
        ALL.add(new Opt(key, page, Kind.SLIDER, min, max, step, null, false, unit, needs));
    }

    private static void numbers(String page, String key, int needs, String unit, int... values) {
        ALL.add(new Opt(key, page, Kind.CHOICE, 0, 0, 1, values, false, unit, needs));
    }

    private static void named(String page, String key, int needs, int count) {
        int[] v = new int[count];
        for (int i = 0; i < count; i++) v[i] = i;
        ALL.add(new Opt(key, page, Kind.CHOICE, 0, count - 1, 1, v, true, "", needs));
    }

    static {
        final int S = NEEDS_SHADERS, RT = NEEDS_SHADERS | NEEDS_RT;
        toggle("main", "shaders", 0);
        named("main", "style", S, 3);
        named("style", "skyStyle", S, 2);
        named("style", "sunMoonStyle", S, 2);
        named("style", "cloudStyle", S, 2);
        named("style", "colorGrade", S, 3);
        toggle("style", "pixelLighting", S);
        toggle("input", "ctrlClickRightClick", 0);
        named("input", "trackpadAim", 0, 3);
        slider("input", "trackpadSensitivity", 0, 10, 300, 5, "%");
        slider("input", "mouseSensitivity", 0, 10, 300, 5, "%");
        toggle("input", "palmRejection", 0);
        slider("input", "palmSize", 0, 6, 60, 1, "");
        slider("input", "trackpadSettle", 0, 0, 300, 10, " ms");
        toggle("input", "trackpadOneContact", 0);
        numbers("input", "trackpadJumpLimit", 0, " pt", 0, 40, 80, 160, 320);
        slider("input", "mouseGrace", 0, 5, 50, 5, "/10 s");
        toggle("detail", "retina", 0);
        toggle("detail", "overlapFrames", S);
        numbers("detail", "maxRenderDistance", 0, " chunks", 32, 48, 64);
        toggle("detail", "smartLeaves", 0);
        numbers("detail", "leavesDetailDistance", 0, " chunks", 0, 4, 6, 8, 12, 16, 24, 32);

        toggle("lighting", "shadows", S);
        numbers("lighting", "shadowResolution", S, "", Config.SHADOW_RESOLUTIONS);
        numbers("lighting", "shadowDistance", S, " blocks", Config.SHADOW_DISTANCES);
        toggle("lighting", "playerShadow", S);
        toggle("lighting", "plantShadows", S);
        toggle("lighting", "glassShadows", S);
        toggle("lighting", "colouredBlockLight", S);
        slider("lighting", "foliageTranslucency", S, 0, 200, 5, "%");
        toggle("lighting", "ssao", S);
        toggle("lighting", "waving", S);
        toggle("lighting", "autoExposure", S);
        slider("lighting", "exposure", S, 25, 400, 5, "%");
        slider("lighting", "sunBrightness", S, 25, 300, 5, "%");
        slider("lighting", "skyLightBrightness", S, 25, 300, 5, "%");
        slider("lighting", "blockLightBrightness", S, 25, 300, 5, "%");
        slider("lighting", "blockLightWarmth", S, 0, 200, 5, "%");
        slider("lighting", "minimumLight", S, 0, 400, 10, "%");
        toggle("lighting", "heldLight", S);

        toggle("materials", "pbr", S);
        named("materials", "pbrFormat", S, 2);
        slider("materials", "pbrNormalStrength", S, 0, 200, 5, "%");
        slider("materials", "pbrSpecularStrength", S, 0, 200, 5, "%");
        slider("materials", "pbrEmissionStrength", S, 0, 300, 5, "%");
        toggle("materials", "pbrEmissiveLight", S);
        named("materials", "reflections", S, 3);
        slider("materials", "roughReflections", S, 0, 100, 5, "%");
        named("materials", "roughReflectionQuality", S, 3);
        slider("materials", "reflectionStrength", S, 0, 200, 5, "%");
        slider("materials", "specularHighlights", S, 0, 200, 5, "%");
        toggle("materials", "reflectionSkyDetails", S);
        slider("materials", "reflectionDistance", S, 16, 128, 8, " blocks");
        slider("materials", "rainWetness", S, 0, 200, 10, "%");
        toggle("materials", "rainPuddles", S);
        toggle("materials", "pom", S);
        slider("materials", "pomDepth", S, 5, 50, 1, "%");
        named("materials", "pomQuality", S, 4);
        slider("materials", "pomDistance", S, 8, 64, 4, " blocks");

        toggle("water", "water", S);
        named("water", "waterStyle", S, WATER_STYLE_VALUES.length);
        slider("water", "waterWaveStrength", S, 0, 250, 5, "%");
        slider("water", "waterWaveSize", S, 25, 300, 5, "%");
        slider("water", "waterWaveSpeed", S, 0, 300, 5, "%");
        slider("water", "waterWaveDirection", S, 0, 345, 15, "\u00b0");
        slider("water", "waterWaveAlignment", S, 0, 100, 5, "%");
        slider("water", "waterWaveSwell", S, 0, 200, 5, "%");
        slider("water", "waterWaveRipples", S, 0, 200, 5, "%");
        numbers("water", "waterWavePixels", S, " per block", 0, 8, 16, 32, 64);
        toggle("water", "waterCalmIndoors", S);
        toggle("water", "waterRainRipples", S);
        slider("water", "waterTextureColor", S, 0, 100, 5, "%");
        slider("water", "waterTextureOpacity", S, 0, 100, 5, "%");
        slider("water", "waterTextureNormals", S, 0, 200, 5, "%");
        slider("water", "waterTexturePattern", S, 0, 200, 5, "%");
        toggle("lighting", "entitiesInEngine", S);
        slider("water", "waterCaustics", S, 0, 200, 5, "%");
        slider("water", "waterReflectivity", S, 2, 25, 1, "%");
        slider("water", "waterSunReflection", S, 0, 300, 5, "%");
        slider("water", "waterReflectionDistortion", S, 0, 200, 10, "%");
        slider("water", "waterRefraction", S, 0, 300, 5, "%");
        slider("water", "waterClarity", S, 2, 48, 1, " blocks");
        slider("water", "waterColorR", S, 25, 300, 5, "%");
        slider("water", "waterColorG", S, 25, 300, 5, "%");
        slider("water", "waterColorB", S, 25, 300, 5, "%");
        toggle("water", "waterBiomeTint", S);
        slider("water", "waterFoam", S, 0, 150, 5, "%");
        slider("water", "waterFoamWidth", S, 25, 300, 5, "%");
        slider("water", "underwaterVisibility", S, 8, 128, 4, " blocks");
        slider("water", "underwaterDistortion", S, 0, 200, 10, "%");
        toggle("water", "underwaterOverlay", 0);
        toggle("water", "hideUnderwaterParticles", S);

        toggle("sky", "sky", S);
        toggle("sky", "clouds", S);
        named("sky", "rainStyle", S, 2);
        slider("sky", "rainOpacity", S, 10, 100, 5, "%");
        toggle("sky", "volumetrics", S);
        slider("sky", "cloudCoverage", S, 0, 200, 5, "%");
        slider("sky", "cloudSpeed", S, 0, 400, 10, "%");
        slider("sky", "hazeDensity", S, 0, 400, 10, "%");
        slider("sky", "starBrightness", S, 0, 300, 10, "%");

        toggle("post", "taa", S);
        toggle("post", "bloom", S);
        slider("post", "bloomStrength", S, 0, 300, 5, "%");
        slider("post", "vignette", S, 0, 300, 10, "%");
        slider("post", "sharpening", S, 0, 300, 10, "%");
        slider("post", "saturation", S, 0, 200, 5, "%");
        slider("post", "contrast", S, 50, 150, 5, "%");

        named("metalfx", "upscaling", S, 4);
        slider("metalfx", "renderScale", S, 33, 100, 1, "%");
        toggle("metalfx", "frameInterpolation", S);

        named("rt", "rtLighting", RT, 3);
        toggle("rt", "rtShadows", RT);
        slider("rt", "rtShadowSoftness", RT, 0, 100, 5, "%");
        toggle("rt", "rtReflections", RT);
        slider("rt", "rtReflectionDistance", RT, 32, 512, 16, " blocks");
        toggle("rt", "rtAmbientOcclusion", RT);
        slider("rt", "rtAoRadius", RT, 10, 80, 5, "/10 blocks");
        named("rt", "rtAoRays", RT, 4);
        named("rt", "globalIllumination", S, 3);
        slider("rt", "globalIlluminationStrength", S, 0, 300, 10, "%");
        named("rt", "globalIlluminationQuality", S, 3);
        slider("rt", "giDistance", S, 16, 128, 8, " blocks");
        toggle("rt", "rtBlockLight", RT);
        named("rt", "rtBlockLightRays", RT, 3);
        toggle("rt", "rtSkyLight", RT);
        toggle("rt", "rtEntities", RT);
    }
}
