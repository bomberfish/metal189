package metal189.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import metal189.world.EntityCapture;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Mobs in Water (EntityCapture): each entity in water is submitted once into the engine's capture
 * and then to Minecraft without the layers the engine draws.
 */
@Mixin(LevelRenderer.class)
public class EntitySubmitMixin {
    @Inject(method = "submitEntities", at = @At("HEAD"))
    private void metal189$begin(CallbackInfo ci) { EntityCapture.beginFrame(); }

    @WrapOperation(method = "submitEntities", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/client/renderer/state/level/CameraRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V"))
    private void metal189$submit(EntityRenderDispatcher d, EntityRenderState s, CameraRenderState cam, double x, double y, double z, PoseStack ps,
                                 SubmitNodeCollector c, Operation<Void> op) {
        if (EntityCapture.capture(d, s, cam, x, y, z, ps)) op.call(d, s, cam, x, y, z, ps, EntityCapture.without(c));
        else op.call(d, s, cam, x, y, z, ps, c);
    }
}
