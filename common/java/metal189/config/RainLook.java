package metal189.config;

/**
 * Soft Rain: the rain texture's streaks made neutral (vanilla's are strongly blue, about
 * (0.28, 0.40, 0.76) on average) and tinted each frame by the sky, so rain takes on the light
 * of the weather around it, as overcast rain does, instead of a fixed blue. The versions bind the
 * soft texture and pass the tint to the streaks' vertex colour (their weather renderers).
 */
public final class RainLook {
    private RainLook() {}

    /** Linear RGB tint and opacity for this frame's rain streaks: {r, g, b, alpha multiplier}. */
    public static final float[] TINT = {1f, 1f, 1f, 1f};

    public static boolean soft() { return Config.rainStyle == 1; }

    /** Each frame, from the sky colour Minecraft gives the engine (0..1). */
    public static void sky(float r, float g, float b) {
        float m = Math.max(1e-3f, Math.max(r, Math.max(g, b)));
        // the sky's hue at full value, mostly washed out: grey-white streaks with a cast of the sky
        float k = 0.3f;
        TINT[0] = 1f - k + k * r / m;
        TINT[1] = 1f - k + k * g / m;
        TINT[2] = 1f - k + k * b / m;
        TINT[3] = Config.rainOpacity / 100f;
    }

    /**
     * One texel of the soft texture from the original's (straight alpha, 0..255 channels): its
     * alpha kept, its colour a near-white grey following the original's brightness.
     */
    public static int[] soften(int r, int g, int b, int a) {
        float lum = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f;
        int v = Math.round(255f * Math.min(1f, 0.78f + 0.3f * lum));
        return new int[] {v, v, v, a};
    }
}
