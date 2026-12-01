package metal189.mixin;

import metal189.world.Pipeline;
import metal189.world.WorldRender;
import net.minecraft.client.renderer.GameRenderer;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(GameRenderer.class)
public class GameRendererMixin {
    /** The engine draws translucent terrain itself: the classic order keeps it in the Main pass, where it is skipped. */
    @Inject(method = "useImprovedTransparency", at = @At("HEAD"), cancellable = true)
    private void metal189$transparency(CallbackInfoReturnable<Boolean> cir) {
        if (Pipeline.advanced()) cir.setReturnValue(false);
    }

    /** The level's projection as Minecraft draws with it (view bobbing included), for the engine. */
    @ModifyArg(method = "renderLevel", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/ProjectionMatrixBuffer;getBuffer(Lorg/joml/Matrix4f;)Lcom/mojang/renderpearl/api/buffers/GpuBufferSlice;"))
    private Matrix4f metal189$projection(Matrix4f projection) {
        WorldRender.projection.set((Matrix4fc) projection);
        return projection;
    }
}
