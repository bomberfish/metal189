package metal189.mc1211.mixin;

import com.mojang.blaze3d.platform.Window;
import metal189.mc1211.world.Retina;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Retina Resolution off: Minecraft's framebuffer is the window's size in points (Retina). */
@Mixin(Window.class)
public class WindowMixin {
    @Shadow
    @Final
    private long window;
    @Shadow
    private int framebufferWidth;
    @Shadow
    private int framebufferHeight;

    @Inject(method = "refreshFramebufferSize", at = @At("RETURN"))
    private void metal189$refresh(CallbackInfo ci) {
        int[] s = Retina.adjust(this.window, this.framebufferWidth, this.framebufferHeight);
        this.framebufferWidth = s[0];
        this.framebufferHeight = s[1];
    }

    @ModifyVariable(method = "onFramebufferResize", at = @At("HEAD"), argsOnly = true, ordinal = 0)
    private int metal189$width(int w) { return Retina.adjust(this.window, w, 1)[0]; }

    @ModifyVariable(method = "onFramebufferResize", at = @At("HEAD"), argsOnly = true, ordinal = 1)
    private int metal189$height(int h) { return Retina.adjust(this.window, 1, h)[1]; }
}
