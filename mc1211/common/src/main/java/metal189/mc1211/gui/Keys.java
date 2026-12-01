package metal189.mc1211.gui;

import metal189.config.Config;
import metal189.mc1211.world.Pipeline;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/** The mod's key mappings (registered by each loader): K toggles shaders; the settings key is unbound by default. */
public final class Keys {
    private Keys() {}

    public static final String CATEGORY = "key.categories.metal189";
    public static final KeyMapping TOGGLE = new KeyMapping("key.metal189.toggle", GLFW.GLFW_KEY_K, CATEGORY);
    public static final KeyMapping SETTINGS = new KeyMapping("key.metal189.settings", GLFW.GLFW_KEY_UNKNOWN, CATEGORY);
    public static final KeyMapping[] ALL = {TOGGLE, SETTINGS};

    /** Each client tick. */
    public static void handle(Minecraft mc) {
        while (TOGGLE.consumeClick()) {
            Pipeline.toggle();
            mc.gui.setOverlayMessage(Component.translatable(Config.shaders ? "metal189.msg.on" : "metal189.msg.off"), false);
        }
        while (SETTINGS.consumeClick()) mc.setScreen(new SettingsScreen(mc.screen));
    }
}
