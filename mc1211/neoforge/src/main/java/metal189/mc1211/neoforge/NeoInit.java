package metal189.mc1211.neoforge;

import metal189.mc1211.Metal189;
import metal189.mc1211.gui.Keys;
import metal189.mc1211.gui.SettingsScreen;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.common.NeoForge;

/** NeoForge entry: the engine, the key mappings, the settings screen in the mod list. */
@Mod(value = "metal189", dist = Dist.CLIENT)
public class NeoInit {
    public NeoInit(IEventBus modBus, ModContainer container) {
        Metal189.init(FMLPaths.CONFIGDIR.get(), FMLPaths.GAMEDIR.get());
        modBus.addListener((RegisterKeyMappingsEvent e) -> {
            for (KeyMapping k : Keys.ALL) e.register(k);
        });
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post e) -> Keys.handle(Minecraft.getInstance()));
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new SettingsScreen(parent));
        // Create's moving parts lit by the engine (Flywheel's classes are only touched when it is there)
        if (net.neoforged.fml.ModList.get().isLoaded("flywheel")) metal189.mc1211.neoforge.flywheel.FlywheelSupport.init();
    }
}
