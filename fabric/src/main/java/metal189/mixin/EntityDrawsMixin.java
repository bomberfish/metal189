package metal189.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import metal189.world.EntityDraws;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.feature.FeatureRenderDispatcher;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/** Entities in Engine: the level's prepared frame, as soon as it is prepared (EntityDraws). */
@Mixin(LevelRenderer.class)
public class EntityDrawsMixin {
    @Shadow
    @Final
    private FeatureRenderDispatcher featureRenderDispatcher;

    @Shadow
    @Final
    private net.minecraft.client.renderer.entity.EntityRenderDispatcher entityRenderDispatcher;

    /** Player Shadow: the first-person player, for the engine's shadow and ray tracing only (PlayerCapture). */
    @org.spongepowered.asm.mixin.injection.Inject(method = "submitEntities", at = @At("HEAD"))
    private void metal189$player(com.mojang.blaze3d.vertex.PoseStack ps, net.minecraft.client.renderer.state.level.LevelRenderState state,
                                 net.minecraft.client.renderer.SubmitNodeCollector collector, org.spongepowered.asm.mixin.injection.callback.CallbackInfo ci) {
        metal189.world.PlayerCapture.capture(this.entityRenderDispatcher, state.cameraRenderState, ps);
    }

    @ModifyExpressionValue(method = "render", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"))
    private FeatureRenderDispatcher.PreparedFrame metal189$prepared(FeatureRenderDispatcher.PreparedFrame frame) {
        EntityDraws.collect(this.featureRenderDispatcher, frame);
        return frame;
    }
}
