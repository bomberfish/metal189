package metal189.mc1211.mixin;

import metal189.mc1211.world.Mesher;
import metal189.mc1211.world.WorldRender;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.renderer.GameRenderer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.LightTexture;
import net.minecraft.client.renderer.RenderType;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * The engine's world in Minecraft's level rendering: drawn and composited where the terrain
 * would be (before the solid layer); Minecraft's terrain layers, sky and clouds then skipped.
 */
@Mixin(LevelRenderer.class)
public class LevelRendererMixin {
    @Inject(method = "renderLevel", at = @At("HEAD"))
    private void metal189$begin(DeltaTracker delta, boolean outline, Camera camera, GameRenderer gameRenderer, LightTexture light,
                                Matrix4f view, Matrix4f projection, CallbackInfo ci) {
        WorldRender.beginFrame();
    }

    @Inject(method = "renderLevel", at = @At(value = "INVOKE", ordinal = 0,
        target = "Lnet/minecraft/client/renderer/LevelRenderer;renderSectionLayer(Lnet/minecraft/client/renderer/RenderType;DDDLorg/joml/Matrix4f;Lorg/joml/Matrix4f;)V"))
    private void metal189$world(DeltaTracker delta, boolean outline, Camera camera, GameRenderer gameRenderer, LightTexture light,
                                Matrix4f view, Matrix4f projection, CallbackInfo ci) {
        WorldRender.render((LevelRenderer) (Object) this, camera, gameRenderer, view, projection, delta.getGameTimeDeltaPartialTick(false));
    }

    @Inject(method = "renderSectionLayer", at = @At("HEAD"), cancellable = true)
    private void metal189$terrain(RenderType type, double x, double y, double z, Matrix4f view, Matrix4f projection, CallbackInfo ci) {
        if (WorldRender.drawn()) ci.cancel();
    }

    @Inject(method = "renderSky", at = @At("HEAD"), cancellable = true)
    private void metal189$sky(CallbackInfo ci) {
        if (WorldRender.drawsWorld()) ci.cancel();
    }

    @Inject(method = "renderClouds", at = @At("HEAD"), cancellable = true)
    private void metal189$clouds(CallbackInfo ci) {
        if (WorldRender.drawn()) ci.cancel();
    }

    @Inject(method = "allChanged", at = @At("HEAD"))
    private void metal189$allChanged(CallbackInfo ci) { Mesher.reset(); }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void metal189$setLevel(CallbackInfo ci) { Mesher.reset(); }
}
