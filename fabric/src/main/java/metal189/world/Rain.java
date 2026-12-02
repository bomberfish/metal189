package metal189.world;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.InputStream;
import metal189.backend.Mtl;
import metal189.config.RainLook;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;

/** Soft Rain on 26.3 (RainLook): the soft texture, made from the resource packs' rain texture. */
public final class Rain {
    private Rain() {}

    private static final Identifier VANILLA = Identifier.withDefaultNamespace("textures/environment/rain.png");
    private static final Identifier SOFT = Identifier.fromNamespaceAndPath("metal189", "textures/environment/rain_soft.png");
    private static boolean made, failed;

    public static boolean active() { return RainLook.soft() && Pipeline.advanced(); }

    /** The texture rain is drawn with (WeatherEffectRendererMixin). */
    public static Identifier texture(Identifier original) {
        if (!active() || !VANILLA.equals(original)) return original;
        if (!made && !failed) make();
        return made ? SOFT : original;
    }

    /** Resource packs reloaded: made again from the new rain texture when next drawn. */
    public static void reload() {
        made = false;
        failed = false;
    }

    private static void make() {
        Minecraft mc = Minecraft.getInstance();
        try (InputStream in = mc.getResourceManager().open(VANILLA)) {
            NativeImage img = NativeImage.read(in);
            for (int y = 0; y < img.getHeight(); y++)
                for (int x = 0; x < img.getWidth(); x++) {
                    int p = img.getPixel(x, y);   // ARGB
                    int[] o = RainLook.soften((p >> 16) & 255, (p >> 8) & 255, p & 255, p >>> 24);
                    img.setPixel(x, y, (o[3] << 24) | (o[0] << 16) | (o[1] << 8) | o[2]);
                }
            mc.getTextureManager().register(SOFT, new DynamicTexture(() -> "metal189 soft rain", img));
            made = true;
        } catch (Exception e) {
            failed = true;
            Mtl.LOG.warn("metal189: soft rain texture: {}", e.toString());
        }
    }
}
