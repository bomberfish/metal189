package metal189.mixin;

import metal189.gui.SettingsScreen;
import net.minecraft.client.Options;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.options.VideoSettingsScreen;
import net.minecraft.network.chat.Component;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** "Rendering..." at the end of Video Settings opens the metal189 settings. */
@Mixin(VideoSettingsScreen.class)
public abstract class VideoSettingsScreenMixin extends OptionsSubScreen {
    private VideoSettingsScreenMixin(Screen lastScreen, Options options, Component title) { super(lastScreen, options, title); }

    @Inject(method = "addOptions", at = @At("TAIL"))
    private void metal189$button(CallbackInfo ci) {
        this.list.addHeader(Component.translatable("metal189.gui.title"));
        this.list.addBig(Button.builder(Component.translatable("metal189.gui.button"), b -> this.minecraft.gui.setScreen(new SettingsScreen(this))).build());
    }
}
