package metal189.mc1211.mixin;

import com.mojang.blaze3d.pipeline.RenderTarget;
import metal189.mc1211.world.Retina;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArgs;
import org.spongepowered.asm.mixin.injection.invoke.arg.Args;

/** Retina Resolution off: the finished frame is stretched to the window's real framebuffer. */
@Mixin(RenderTarget.class)
public class RenderTargetMixin {
    @ModifyArgs(method = "_blitToScreen", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/GlStateManager;_viewport(IIII)V"))
    private void metal189$viewport(Args args) {
        if (!Retina.lowered()) return;
        int[] real = Retina.realFramebuffer(Minecraft.getInstance().getWindow());
        if (real[0] <= 0 || real[1] <= 0) return;
        args.set(2, real[0]);
        args.set(3, real[1]);
    }
}
