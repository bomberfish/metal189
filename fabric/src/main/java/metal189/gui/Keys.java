package metal189.gui;

import com.mojang.blaze3d.platform.InputConstants;
import metal189.config.Config;
import metal189.world.Pipeline;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;

/** The mod's key mappings (added to Minecraft's in OptionsMixin): K toggles shaders; the settings key is unbound by default. */
public final class Keys {
    private Keys() {}

    public static final KeyMapping.Category CATEGORY = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("metal189", "main"));
    public static final KeyMapping TOGGLE = new KeyMapping("key.metal189.toggle", InputConstants.KEY_K, CATEGORY);
    public static final KeyMapping SETTINGS = new KeyMapping("key.metal189.settings", InputConstants.UNKNOWN.getValue(), CATEGORY);
    public static final KeyMapping[] ALL = {TOGGLE, SETTINGS};

    /** Each tick, after Minecraft's own key handling. */
    public static void handle(Minecraft mc) {
        while (TOGGLE.consumeClick()) {
            Pipeline.toggle();
            mc.gui.hud.setOverlayMessage(Component.translatable(Config.shaders ? "metal189.msg.on" : "metal189.msg.off"), false);
        }
        while (SETTINGS.consumeClick()) mc.gui.setScreen(new SettingsScreen(mc.gui.screen()));
    }
}
