package metal189.mc1211.mixin;

import metal189.mc1211.test.TestDriver;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Test scripts run one step per frame. */
@Mixin(Minecraft.class)
public class MinecraftMixin {
    @Inject(method = "runTick", at = @At("HEAD"))
    private void metal189$frame(boolean renderLevel, CallbackInfo ci) { TestDriver.frame((Minecraft) (Object) this); }
}
