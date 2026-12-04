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

    @ModifyExpressionValue(method = "render", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher;prepareFrame(Lnet/minecraft/client/renderer/SubmitNodeStorage;)Lnet/minecraft/client/renderer/feature/FeatureRenderDispatcher$PreparedFrame;"))
    private FeatureRenderDispatcher.PreparedFrame metal189$prepared(FeatureRenderDispatcher.PreparedFrame frame) {
        EntityDraws.collect(this.featureRenderDispatcher, frame);
        return frame;
    }
}
