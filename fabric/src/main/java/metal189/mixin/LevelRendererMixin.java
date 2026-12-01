package metal189.mixin;

import metal189.world.Terrain;
import net.minecraft.client.renderer.LevelRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
public class LevelRendererMixin {
    @Inject(method = "invalidateCompiledGeometry", at = @At("HEAD"))
    private void metal189$invalidate(CallbackInfo ci) { Terrain.clear(); }

    @Inject(method = "resetLevelRenderData", at = @At("HEAD"))
    private void metal189$reset(CallbackInfo ci) { Terrain.clear(); }
}
