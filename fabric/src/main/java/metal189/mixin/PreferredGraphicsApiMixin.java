package metal189.mixin;

import com.mojang.renderpearl.api.device.GpuBackend;
import metal189.backend.MetalBackend;
import metal189.backend.Mtl;
import net.minecraft.client.PreferredGraphicsApi;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Metal first; Minecraft's own backends stay behind it as fallbacks. -Dmetal189.disable=true skips it. */
@Mixin(PreferredGraphicsApi.class)
public class PreferredGraphicsApiMixin {
    @Unique
    private static boolean metal189$logged;

    @Inject(method = "getBackendsToTry", at = @At("RETURN"), cancellable = true)
    private void metal189$preferMetal(CallbackInfoReturnable<GpuBackend[]> cir) {
        if (Boolean.getBoolean("metal189.disable")) return;
        String reason = MetalBackend.unsupportedReason();
        if (reason != null) {
            if (!metal189$logged) {
                metal189$logged = true;
                Mtl.LOG.warn("metal189 is off because {}; using Minecraft's renderer", reason);
            }
            return;
        }
        GpuBackend[] vanilla = cir.getReturnValue();
        GpuBackend[] backends = new GpuBackend[vanilla.length + 1];
        backends[0] = new MetalBackend();
        System.arraycopy(vanilla, 0, backends, 1, vanilla.length);
        cir.setReturnValue(backends);
    }
}
