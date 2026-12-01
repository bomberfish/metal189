package metal189.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.resources.language.ClientLanguage;
import net.minecraft.locale.Language;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

/**
 * The mod's translations. Without Fabric API nothing adds mod assets to the resource manager,
 * so they are read from the mod's jar; resource packs that translate the same keys win.
 */
@Mixin(ClientLanguage.class)
public class ClientLanguageMixin {
    @ModifyArg(method = "loadFrom", at = @At(value = "INVOKE", target = "Ljava/util/Map;copyOf(Ljava/util/Map;)Ljava/util/Map;"))
    private static Map<String, String> metal189$translations(Map<String, String> translations, @Local(argsOnly = true) List<String> languageStack) {
        for (int i = languageStack.size() - 1; i >= 0; i--) {
            String path = String.format(Locale.ROOT, "/assets/metal189/lang/%s.json", languageStack.get(i));
            try (InputStream in = ClientLanguageMixin.class.getResourceAsStream(path)) {
                if (in != null) Language.loadFromJson(in, translations::putIfAbsent);
            } catch (IOException ignored) {
            }
        }
        return translations;
    }
}
