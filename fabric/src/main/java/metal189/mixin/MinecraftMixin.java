package metal189.mixin;

import metal189.test.TestDriver;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
public class MinecraftMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void metal189$frame(boolean advanceGameTime, CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        metal189.engine.Eng.pointerGrabbed(mc.mouseHandler.isMouseGrabbed() && mc.gui.screen() == null);
        TestDriver.frame((Minecraft) (Object) this);
    }

    @Inject(method = "handleKeybinds", at = @At("TAIL"))
    private void metal189$keys(CallbackInfo ci) {
        metal189.gui.Keys.handle((Minecraft) (Object) this);
    }
}
