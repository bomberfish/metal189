package metal189.mixin;

import java.util.Arrays;
import metal189.gui.Keys;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Options;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Mutable;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The mod's key mappings join Minecraft's before the options file is read, so their bindings are saved and loaded with the rest. */
@Mixin(Options.class)
public class OptionsMixin {
    @Shadow
    @Final
    @Mutable
    public KeyMapping[] keyMappings;

    @Inject(method = "load", at = @At("HEAD"))
    private void metal189$keys(CallbackInfo ci) {
        if (Arrays.asList(this.keyMappings).contains(Keys.TOGGLE)) return;
        KeyMapping[] all = Arrays.copyOf(this.keyMappings, this.keyMappings.length + Keys.ALL.length);
        System.arraycopy(Keys.ALL, 0, all, this.keyMappings.length, Keys.ALL.length);
        this.keyMappings = all;
    }
}
