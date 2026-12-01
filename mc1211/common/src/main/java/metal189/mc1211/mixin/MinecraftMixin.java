package metal189.mc1211.mixin;

import metal189.mc1211.test.TestDriver;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Each frame: the Retina Resolution setting applied, test scripts run one step. */
@Mixin(Minecraft.class)
public class MinecraftMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void metal189$frame(boolean renderLevel, CallbackInfo ci) {
        Minecraft mc = (Minecraft) (Object) this;
        metal189.mc1211.world.Retina.tick(mc);
        if (metal189.mc1211.Metal189.ok()) metal189.mc1211.engine.Natives.pointerGrabbed(mc.mouseHandler.isMouseGrabbed() && mc.screen == null);
        TestDriver.frame((Minecraft) (Object) this);
    }
}
