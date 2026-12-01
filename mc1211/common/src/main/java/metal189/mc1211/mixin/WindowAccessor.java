package metal189.mc1211.mixin;

import com.mojang.blaze3d.platform.Window;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

@Mixin(Window.class)
public interface WindowAccessor {
    @Invoker("refreshFramebufferSize")
    void metal189$refreshFramebufferSize();
}
