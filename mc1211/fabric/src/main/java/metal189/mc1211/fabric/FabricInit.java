package metal189.mc1211.fabric;

import metal189.mc1211.Metal189;
import metal189.mc1211.gui.Keys;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keybinding.v1.KeyBindingHelper;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;

/** Fabric entry: the engine, the key mappings. */
public class FabricInit implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        Metal189.init(FabricLoader.getInstance().getConfigDir(), FabricLoader.getInstance().getGameDir());
        for (KeyMapping k : Keys.ALL) KeyBindingHelper.registerKeyBinding(k);
        ClientTickEvents.END_CLIENT_TICK.register(Keys::handle);
    }
}
