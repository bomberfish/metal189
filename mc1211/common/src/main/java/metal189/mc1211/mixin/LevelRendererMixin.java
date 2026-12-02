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
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.Slice;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;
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

    // Soft Rain: the soft texture and the sky's tint for rain (not snow: between the two textures)
    @ModifyArg(method = "renderSnowAndRain", index = 1, at = @At(value = "INVOKE", ordinal = 0,
        target = "Lcom/mojang/blaze3d/systems/RenderSystem;setShaderTexture(ILnet/minecraft/resources/ResourceLocation;)V"))
    private ResourceLocation metal189$rainTexture(ResourceLocation tex) { return metal189.mc1211.world.Rain.texture(tex); }

    @ModifyArgs(method = "renderSnowAndRain",
        at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/vertex/VertexConsumer;setColor(FFFF)Lcom/mojang/blaze3d/vertex/VertexConsumer;"),
        slice = @Slice(from = @At(value = "INVOKE", ordinal = 0,
                           target = "Lcom/mojang/blaze3d/systems/RenderSystem;setShaderTexture(ILnet/minecraft/resources/ResourceLocation;)V"),
                       to = @At(value = "INVOKE", ordinal = 1,
                           target = "Lcom/mojang/blaze3d/systems/RenderSystem;setShaderTexture(ILnet/minecraft/resources/ResourceLocation;)V")))
    private void metal189$rainColor(Args a) {
        if (!metal189.mc1211.world.Rain.active()) return;
        float[] t = metal189.config.RainLook.TINT;
        a.set(0, (float) a.get(0) * t[0]);
        a.set(1, (float) a.get(1) * t[1]);
        a.set(2, (float) a.get(2) * t[2]);
        a.set(3, Math.min(1f, (float) a.get(3) * t[3]));
    }

    // Mobs in Water: an entity the engine drew (EntityCapture) keeps only the layers it did not
    @ModifyArgs(method = "renderEntity", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;render(Lnet/minecraft/world/entity/Entity;DDDFFLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/MultiBufferSource;I)V"))
    private void metal189$capturedEntity(Args a) {
        if (!WorldRender.drawn()) return;
        net.minecraft.world.entity.Entity e = a.get(0);
        if (metal189.mc1211.world.EntityCapture.captured(e))
            a.set(7, metal189.mc1211.world.EntityCapture.without(a.<net.minecraft.client.renderer.MultiBufferSource>get(7)));
    }

    @Inject(method = "allChanged", at = @At("HEAD"))
    private void metal189$allChanged(CallbackInfo ci) { Mesher.reset(); }

    @Inject(method = "setLevel", at = @At("HEAD"))
    private void metal189$setLevel(CallbackInfo ci) { Mesher.reset(); }
}
