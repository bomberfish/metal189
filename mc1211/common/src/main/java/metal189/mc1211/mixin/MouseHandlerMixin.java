package metal189.mc1211.mixin;

import metal189.mc1211.test.TestDriver;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Test clients leave the pointer alone. */
@Mixin(MouseHandler.class)
public class MouseHandlerMixin {
    @Inject(method = "grabMouse", at = @At("HEAD"), cancellable = true)
    private void metal189$grab(CallbackInfo ci) {
        if (TestDriver.active()) ci.cancel();
    }
}
