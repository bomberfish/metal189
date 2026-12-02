package metal189.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import metal189.config.RainLook;
import metal189.world.Rain;
import net.minecraft.client.renderer.WeatherEffectRenderer;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Soft Rain (RainLook): the soft texture for rain, and the sky's tint on rain's columns (not snow's). */
@Mixin(WeatherEffectRenderer.class)
public class WeatherEffectRendererMixin {
    @Unique
    private static boolean metal189$rainPass;

    @ModifyArg(method = "prepare", index = 0, at = @At(value = "INVOKE", ordinal = 0,
        target = "Lnet/minecraft/client/renderer/texture/TextureManager;getTexture(Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/texture/AbstractTexture;"))
    private Identifier metal189$rainTexture(Identifier tex) { return Rain.texture(tex); }

    // prepare() builds rain's columns (prepareInstances, first call) and then snow's (second)
    @Inject(method = "prepare", at = @At(value = "INVOKE", ordinal = 0,
        target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;prepareInstances(Lcom/mojang/blaze3d/vertex/VertexConsumer;Ljava/util/List;Lnet/minecraft/world/phys/Vec3;FIF)V"))
    private void metal189$rainStart(CallbackInfo ci) { metal189$rainPass = true; }

    @Inject(method = "prepare", at = @At(value = "INVOKE", ordinal = 1,
        target = "Lnet/minecraft/client/renderer/WeatherEffectRenderer;prepareInstances(Lcom/mojang/blaze3d/vertex/VertexConsumer;Ljava/util/List;Lnet/minecraft/world/phys/Vec3;FIF)V"))
    private void metal189$rainEnd(CallbackInfo ci) { metal189$rainPass = false; }

    @ModifyExpressionValue(method = "prepareInstances", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/ARGB;white(F)I"))
    private int metal189$rainColor(int c) {
        if (!metal189$rainPass || !Rain.active()) return c;
        float[] t = RainLook.TINT;
        int a = Math.min(255, Math.round((c >>> 24) * t[3]));
        int r = Math.round(((c >> 16) & 255) * t[0]), g = Math.round(((c >> 8) & 255) * t[1]), b = Math.round((c & 255) * t[2]);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }
}
