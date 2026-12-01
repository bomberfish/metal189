package metal189.mc1211.mixin;

import metal189.mc1211.gui.SettingsScreen;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * A "metal189..." button in the top right of Options, so the settings can be reached when
 * another mod (Sodium, Embeddium) replaces Video Settings and its metal189 button with them.
 */
@Mixin(OptionsScreen.class)
public abstract class OptionsScreenMixin extends Screen {
    private OptionsScreenMixin(Component title) { super(title); }

    @Inject(method = "init", at = @At("TAIL"))
    private void metal189$button(CallbackInfo ci) {
        this.addRenderableWidget(Button.builder(Component.translatable("metal189.gui.shortButton"),
            b -> this.minecraft.setScreen(new SettingsScreen(this))).bounds(this.width - 106, 6, 100, 20).build());
    }
}
