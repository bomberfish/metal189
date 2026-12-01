package metal189.mixin;

import metal189.world.WorldRender;
import net.minecraft.client.renderer.SkyRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The engine draws the sky with the world (the sky renderer still extracts its state, which the engine reads). */
@Mixin(SkyRenderer.class)
public class SkyRendererMixin {
    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void metal189$sky(CallbackInfo ci) {
        if (WorldRender.drawsSky()) ci.cancel();
    }
}
