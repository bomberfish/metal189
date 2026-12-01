package metal189.mixin;

import metal189.test.TestDriver;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Test runs never take the pointer (-Dmetal189.test, or -Dmetal189.noGrab=true). */
@Mixin(MouseHandler.class)
public class MouseHandlerMixin {
    @Inject(method = "grabMouse", at = @At("HEAD"), cancellable = true)
    private void metal189$noGrab(CallbackInfo ci) {
        if (TestDriver.active() || Boolean.getBoolean("metal189.noGrab")) ci.cancel();
    }
}
