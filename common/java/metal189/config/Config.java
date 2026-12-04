package metal189.config;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Properties;

/**
 * User settings, persisted to config/metal189.properties. Shared by the 1.8.9 and Fabric mods
 * (common/java): what differs between them goes through {@link Platform}.
 */
public final class Config {
    private Config() {}

    /** What the settings need from the mod they run in. */
    public interface Platform {
        File file();                     // the settings file
        boolean rtAccelerated();         // hardware ray tracing (profiles turn ray tracing on with it)
        void log(boolean warning, String message);
        void applyInput();               // input options changed (the 1.8.9 platform layer)

        /** The option exists on this platform (the settings screens leave out the rest, and pages left empty). */
        default boolean supports(String key) { return true; }
    }

    /** The option exists on the running platform. */
    public static boolean supports(String key) { return platform == null || platform.supports(key); }

    public static Platform platform;

    public static boolean shaders = false;
    public static boolean shadows = true;
    public static int shadowResolution = 4096;
    public static int shadowDistance = 112;
    public static boolean bloom = true;
    public static int bloomStrength = 100;   // percent of the default
    public static boolean sky = true;
    public static boolean water = true;
    public static boolean waving = true;
    public static boolean taa = true;
    public static boolean clouds = true;
    public static boolean volumetrics = true;
    public static boolean autoExposure = true;
    public static boolean ssao = true;
    /** LWJGL's macOS emulation of a right click by Ctrl+left click; off by default (Ctrl+click stays a left click). */
    public static boolean ctrlClickRightClick = false;
    public static boolean smartLeaves = false;           // fancy leaves without the faces between leaf blocks
    public static int leavesDetailDistance = 8;
    public static int maxRenderDistance = 32;            // chunks: the render distance slider's end (vanilla 32)          // chunks; fast leaves past it (0: everywhere as set)
    public static int exposure = 100;        // percent
    public static boolean rtShadows = false;
    public static boolean rtReflections = false;
    public static boolean rtAmbientOcclusion = false;
    public static int rtShadowSoftness = 30;              // the sun's size for ray-traced shadows, percent of 3 degrees
    public static int rtReflectionDistance = 256;         // blocks
    public static int rtAoRadius = 25;                    // tenths of a block
    public static int rtAoRays = 1;                       // 0 one, 1 two, 2 four, 3 eight
    public static int giDistance = 48;                    // blocks
    public static int globalIllumination = 0;            // 0 off, 1 world-space (voxels), 2 ray-traced
    public static int globalIlluminationStrength = 100;  // bounce light, percent
    public static int globalIlluminationQuality = 0;     // rays per texel: 0 one, 1 two, 2 four
    /** Ray-traced block light: torches, lava and other light-giving blocks cast shadows (lights from the voxel volume). */
    public static boolean rtBlockLight = false;
    public static int rtBlockLightRays = 1;              // shadow rays per pixel: 0 one, 1 two, 2 four
    /** Ray-traced sky light: how much sky a point sees comes from the GI rays instead of the lightmap. */
    public static boolean rtSkyLight = false;
    /** The ray-traced lighting level the menu last set (0 off, 1 partial, 2 full); the settings it sets decide. */
    public static int rtLighting = 0;
    // look (Style page); style is the preset they add up to (Options.applyStyle)
    public static int style = 0;                  // 0 realistic, 1 stylized, 2 vivid
    public static int skyStyle = 0;               // 0 physical, 1 painted
    public static int sunMoonStyle = 0;           // 0 round, 1 square
    public static int cloudStyle = 0;             // 0 volumetric, 1 blocky
    public static boolean pixelLighting = false;  // shadows and light in whole texture pixels
    public static int colorGrade = 0;             // 0 filmic, 1 vibrant, 2 soft
    /** Entities (and the first-person player) in ray-traced reflections, AO and GI. */
    public static boolean rtEntities = true;
    /** Shaders mode: the first-person player casts a shadow (and appears in ray tracing). */
    public static boolean playerShadow = true;
    public static boolean plantShadows = true;
    public static boolean glassShadows = true;          // stained glass colours the light through it
    public static boolean colouredBlockLight = true;    // coloured lights; block light through stained glass        // grass, flowers and crops cast shadows
    public static int sunBrightness = 100;            // percent (sun and moon)
    public static int skyLightBrightness = 100;
    public static int blockLightBrightness = 100;
    public static int blockLightWarmth = 100;         // 0 neutral white, 100 vanilla-like orange, 200 amber
    public static int minimumLight = 100;             // the faint light in pitch-dark caves
    public static boolean heldLight = true;           // light sources in hand light their surroundings
    public static int cloudCoverage = 100;
    public static int cloudSpeed = 100;
    public static int hazeDensity = 100;
    public static int starBrightness = 100;
    public static int vignette = 100;
    public static int sharpening = 100;
    public static int saturation = 100;
    public static int contrast = 100;
    public static int foliageTranslucency = 100;      // percent: sunlight shining through leaves and plants

    // water (shaders mode)
    // the style is a preset (Options.WATER_STYLE_*): 0 smooth waves, 1 pixel waves, 2 vanilla
    // texture, 3 flat, 4 textured waves; it sets the wave and texture options below
    public static int waterStyle = 0;
    public static int waterWaveStrength = 100;    // percent
    public static int waterWaveSize = 100;
    public static int waterWaveSpeed = 100;
    public static int waterWaveDirection = 0;     // degrees: where the waves roll towards
    public static int waterWaveAlignment = 0;     // percent: 0 crossing seas, 100 parallel swells
    public static int waterWaveSwell = 100;       // percent: the long waves
    public static int waterWaveRipples = 100;     // percent: the short ones
    public static int waterWavePixels = 0;        // steps per block (0 smooth, 8, 16, 32, 64)
    public static int waterCaustics = 100;        // percent
    public static int waterTextureColor = 0;      // percent: the water's colour from the vanilla texture
    public static int waterTextureOpacity = 0;    // percent: the vanilla texture drawn on the surface
    public static int waterTextureNormals = 0;    // percent: waves made from the vanilla texture's pattern
    public static int waterTexturePattern = 0;
    public static boolean entitiesInEngine = true;    // mobs, players and block entities drawn by the engine (lit, shadowed, under water, in RT)    // percent: the vanilla texture's pattern in the water's tone, glints and foam
    public static boolean waterCalmIndoors = true;
    public static int waterReflectivity = 4;      // reflectance facing the surface, percent (2 = physical)
    public static int waterSunReflection = 100;
    public static int waterReflectionDistortion = 100;   // how far the waves bend reflections, percent
    public static int waterRefraction = 100;
    public static int waterFoam = 0;
    public static int waterFoamWidth = 100;
    public static int waterClarity = 10;          // blocks until half the light is gone
    public static int waterColorR = 100, waterColorG = 100, waterColorB = 100;
    public static boolean waterBiomeTint = true;
    public static int underwaterVisibility = 40;  // blocks until the fog hides half the view
    public static boolean underwaterOverlay = true;  // vanilla's water texture over the screen (both renderers)
    public static boolean waterRainRipples = true;
    public static int underwaterDistortion = 100;     // percent
    public static boolean hideUnderwaterParticles = true;   // shaders mode: no vanilla suspended particles in water

    // materials (resource-pack PBR textures)
    public static boolean pbr = true;
    public static int pbrFormat = 0;              // 0 LabPBR, 1 SEUS (older format)
    public static int pbrNormalStrength = 100;    // percent
    public static int pbrSpecularStrength = 100;
    public static int pbrEmissionStrength = 100;
    public static boolean pbrEmissiveLight = true;   // emissive textures give block light (ray-traced and coloured)
    public static int upscaling = 0;              // MetalFX: 0 off, 1 spatial, 2 temporal, 3 denoised (macOS 26)
    public static boolean retina = false;        // the window at the display's full pixel density (Fabric; on restart)
    public static boolean overlapFrames = false;
    public static int rainStyle = 1;                // 0 vanilla, 1 soft (neutral streaks tinted by the sky)
    public static int rainOpacity = 70;             // percent of vanilla's
    // input while in game (1.21.1): trackpad and mouse, told apart per movement
    public static int trackpadAim = 0;              // 0 on, 1 off while a mouse is in use, 2 off
    public static int mouseGrace = 15;              // tenths of a second: a mouse moved this recently is "in use"
    public static int trackpadSensitivity = 100;    // percent of Minecraft's sensitivity
    public static int mouseSensitivity = 100;
    public static boolean palmRejection = true;     // trackpad movement ignored while a palm-sized contact touches
    public static int palmSize = 22;                // contact size (major axis) from which a contact is a palm
    public static int trackpadSettle = 50;          // ms of trackpad movement ignored after a contact lands or lifts
    public static boolean trackpadOneContact = false;   // trackpad movement ignored while two or more contacts touch
    public static int trackpadJumpLimit = 0;        // points per movement above which trackpad movement is ignored (0 off)  // 1.21.1: the world drawn while the last one is shown (one frame late)
    public static int renderScale = 67;           // percent of the output resolution the scene renders at
    public static boolean frameInterpolation = false;   // MetalFX frame interpolation (macOS 26)
    public static int reflections = 2;            // 0 off, 1 screen-space, 2 world-space (ray-traced: RT page)
    public static int roughReflections = 40;      // roughness (percent) up to which surfaces reflect their surroundings
    public static int roughReflectionQuality = 0; // rays per frame: 0 one, 1 two, 2 four
    public static int reflectionStrength = 100;
    public static int specularHighlights = 100;   // the sun's and moon's highlights on blocks
    public static boolean reflectionSkyDetails = true;  // clouds, moon and stars in reflections
    public static int reflectionDistance = 128;   // world-space reflection rays, blocks
    public static int rainWetness = 100;
    public static boolean rainPuddles = true;
    public static boolean pom = true;             // parallax occlusion mapping
    public static int pomDepth = 20;              // percent of a block
    public static int pomQuality = 1;             // 0 low .. 3 ultra (16..128 steps)
    public static int pomDistance = 24;           // blocks

    public static final int[] SHADOW_RESOLUTIONS = {2048, 4096, 8192};
    public static final int[] SHADOW_DISTANCES = {64, 96, 112, 128, 160, 192};

    public static File file() { return platform.file(); }

    public static void load() {
        Options.all();   // the registry records defaults before any value is loaded
        Properties p = new Properties();
        File f = file();
        if (f.isFile()) {
            InputStream in = null;
            try {
                in = new FileInputStream(f);
                p.load(in);
            } catch (IOException e) {
                platform.log(true, "metal189: cannot read " + f + ": " + e);
            } finally {
                if (in != null) try { in.close(); } catch (IOException ignored) {}
            }
        }
        // a first start takes the default (High) profile, ray tracing included on hardware that accelerates it
        if (!f.isFile()) Options.applyProfile(Options.DEFAULT_PROFILE, platform.rtAccelerated());
        apply(p);
        applyInput();
    }

    /** Applies settings read from a file or an import, after bringing older ones up to date; the settings it held. */
    private static int apply(Properties p) {
        // older settings files saved what were then defaults: Ctrl+click = right click
        // (before version 2), shore foam at 100% (before version 3), smart leaves on and a
        // 64-chunk render distance limit (before version 4)
        int version = version(p);
        if (version < 2) p.remove("ctrlClickRightClick");
        if (version < 3) p.remove("waterFoam");
        if (version < 4) {
            p.remove("smartLeaves");
            p.remove("maxRenderDistance");
        }
        // the RT Global Illumination switch became the Global Illumination mode
        String rtGi = p.getProperty("rtGlobalIllumination");
        if (rtGi != null && p.getProperty("globalIllumination") == null)
            p.setProperty("globalIllumination", Boolean.parseBoolean(rtGi.trim()) ? "2" : "0");
        // Pixelated Waves was 1 (16 per block) or 2 (8 per block) before version 6
        String px = p.getProperty("waterWavePixels");
        if (version < 6 && px != null) p.setProperty("waterWavePixels", px.trim().equals("1") ? "16" : px.trim().equals("2") ? "8" : "0");
        int applied = 0;
        for (Options.Opt o : Options.all()) {
            String v = p.getProperty(o.key);
            if (v != null) {
                o.parse(v);
                applied++;
            }
        }
        // Water Style became a preset over finer options (version 5): keep the old style's look
        // (the smooth and pixel styles kept their own wave strength)
        if (version < 5 && p.getProperty("waterStyle") != null) {
            int strength = waterWaveStrength;
            Options.applyWaterStyle(waterStyle);
            if (waterStyle <= 1) waterWaveStrength = strength;
        }
        return applied;
    }

    /** The settings as text (the settings file's format), to share or keep: see importSettings. */
    public static String exportSettings() {
        java.io.StringWriter w = new java.io.StringWriter();
        try {
            settings().store(w, "metal189 settings: Import Settings in the metal189 menu reads this from the clipboard");
        } catch (IOException e) {
            throw new IllegalStateException(e);
        }
        return w.toString();
    }

    /**
     * Applies exported settings (older versions' too) and saves them. Returns how many it
     * held, 0 when the text has none (not metal189 settings); options it leaves out keep
     * their values.
     */
    public static int importSettings(String text) {
        if (text == null) return 0;
        Properties p = new Properties();
        try {
            p.load(new java.io.StringReader(text));
        } catch (IOException | IllegalArgumentException e) {
            return 0;
        }
        boolean any = false;
        for (Options.Opt o : Options.all()) any |= p.getProperty(o.key) != null;
        if (!any) return 0;
        int n = apply(p);
        applyInput();
        save();
        return n;
    }

    /** Writes the export next to the settings file; the file written. */
    public static File exportToFile() throws IOException {
        File f = new File(file().getParentFile(), "metal189-export.properties");
        OutputStream out = new FileOutputStream(f);
        try {
            out.write(exportSettings().getBytes("UTF-8"));
        } finally {
            out.close();
        }
        return f;
    }

    /** The import file next to the settings file (read when the clipboard holds no settings). */
    public static File importFile() { return new File(file().getParentFile(), "metal189-import.properties"); }

    private static Properties settings() {
        Properties p = new Properties();
        p.setProperty("configVersion", Integer.toString(CONFIG_VERSION));
        for (Options.Opt o : Options.all()) p.setProperty(o.key, o.format());
        return p;
    }

    public static void save() {
        Properties p = settings();
        File f = file();
        f.getParentFile().mkdirs();
        OutputStream out = null;
        try {
            out = new FileOutputStream(f);
            p.store(out, "metal189 rendering settings");
        } catch (IOException e) {
            platform.log(true, "metal189: cannot write " + f + ": " + e);
        } finally {
            if (out != null) try { out.close(); } catch (IOException ignored) {}
        }
    }

    private static final int CONFIG_VERSION = 6;

    private static int version(Properties p) {
        try {
            return Integer.parseInt(p.getProperty("configVersion", "1").trim());
        } catch (NumberFormatException e) {
            return 1;
        }
    }

    /** Input options live in the platform layer and apply in both renderers. */
    public static void applyInput() { platform.applyInput(); }

    /** The allowed value closest to v. */
    public static int pick(int v, int[] allowed) {
        int best = allowed[0];
        for (int a : allowed) if (Math.abs(a - v) < Math.abs(best - v)) best = a;
        return best;
    }

    /** The allowed value after v (wrapping). */
    public static int next(int v, int[] allowed) {
        for (int i = 0; i < allowed.length; i++) if (allowed[i] == v) return allowed[(i + 1) % allowed.length];
        return allowed[0];
    }
}
