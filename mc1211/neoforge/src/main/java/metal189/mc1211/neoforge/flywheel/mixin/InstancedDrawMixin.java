package metal189.mc1211.neoforge.flywheel.mixin;

import dev.engine_room.flywheel.backend.engine.instancing.InstancedDraw;
import dev.engine_room.flywheel.backend.engine.instancing.InstancedInstancer;
import dev.engine_room.flywheel.backend.gl.TextureBuffer;
import metal189.mc1211.neoforge.flywheel.Capture;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Flywheel skips the draws the engine drew this frame; it still draws everything else (crumbling too). */
@Mixin(value = InstancedDraw.class, remap = false)
public class InstancedDrawMixin {
    @Shadow
    @Final
    private InstancedInstancer<?> instancer;
    @Shadow
    @Final
    private int indexOfMeshInModel;

    @Inject(method = "render", at = @At("HEAD"), cancellable = true)
    private void metal189$skip(TextureBuffer buffer, CallbackInfo ci) {
        if (Capture.drawnByEngine(this.instancer, this.indexOfMeshInModel)) ci.cancel();
    }
}
