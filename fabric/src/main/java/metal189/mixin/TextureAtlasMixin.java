package metal189.mixin;

import metal189.world.PbrAtlas;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Builds the resource packs' PBR material atlases whenever the block atlas is (re)built. */
@Mixin(TextureAtlas.class)
public class TextureAtlasMixin {
    @Shadow @Final private Identifier location;

    @Inject(method = "upload", at = @At("TAIL"))
    private void metal189$pbr(SpriteLoader.Preparations prep, CallbackInfo ci) {
        if (TextureAtlas.LOCATION_BLOCKS.equals(this.location)) {
            PbrAtlas.onUpload(prep);
            metal189.world.Rain.reload();
        }
    }
}
