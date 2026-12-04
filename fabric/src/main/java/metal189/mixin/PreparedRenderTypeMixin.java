package metal189.mixin;

import com.mojang.renderpearl.api.commands.RenderPass;
import metal189.world.EntityDraws;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Entities in Engine: a draw the engine already drew this frame is skipped. */
@Mixin(PreparedRenderType.class)
public class PreparedRenderTypeMixin {
    @Inject(method = "drawFromBuffer", at = @At("HEAD"), cancellable = true)
    private void metal189$skip(StagedVertexBuffer.ExecuteInfo info, RenderPass pass, CallbackInfo ci) {
        if (EntityDraws.skip(info)) ci.cancel();
    }
}
