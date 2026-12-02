package metal189.mc1211.world;

import com.mojang.blaze3d.platform.NativeImage;
import java.io.InputStream;
import metal189.config.RainLook;
import metal189.mc1211.Metal189;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.ResourceLocation;

/** Soft Rain on 1.21.1 (RainLook): the soft texture, made from the resource packs' rain texture. */
public final class Rain {
    private Rain() {}

    private static final ResourceLocation VANILLA = ResourceLocation.withDefaultNamespace("textures/environment/rain.png");
    private static final ResourceLocation SOFT = ResourceLocation.fromNamespaceAndPath("metal189", "textures/environment/rain_soft.png");
    private static boolean made, failed;

    public static boolean active() { return RainLook.soft() && WorldRender.drawsWorld(); }

    /** The texture rain is drawn with (LevelRendererMixin). */
    public static ResourceLocation texture(ResourceLocation original) {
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
                    int p = img.getPixelRGBA(x, y);   // ABGR
                    int[] o = RainLook.soften(p & 255, (p >> 8) & 255, (p >> 16) & 255, p >>> 24);
                    img.setPixelRGBA(x, y, (o[3] << 24) | (o[2] << 16) | (o[1] << 8) | o[0]);
                }
            mc.getTextureManager().register(SOFT, new DynamicTexture(img));   // (replaces and closes an older one)
            made = true;
        } catch (Exception e) {
            failed = true;
            Metal189.LOG.warn("metal189: soft rain texture: {}", e.toString());
        }
    }
}
