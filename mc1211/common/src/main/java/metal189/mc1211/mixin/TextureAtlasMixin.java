package metal189.mc1211.mixin;

import metal189.mc1211.world.AtlasMirror;
import metal189.mc1211.world.PbrAtlas;
import net.minecraft.client.renderer.texture.SpriteLoader;
import net.minecraft.client.renderer.texture.TextureAtlas;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** The block atlas mirrored into Metal (AtlasMirror), and the resource packs' PBR materials built with it. */
@Mixin(TextureAtlas.class)
public class TextureAtlasMixin {
    @Inject(method = "upload", at = @At("HEAD"))
    private void metal189$begin(SpriteLoader.Preparations prep, CallbackInfo ci) {
        AtlasMirror.begin((TextureAtlas) (Object) this, prep.width(), prep.height(), prep.mipLevel() + 1);
    }

    @Inject(method = "upload", at = @At("TAIL"))
    private void metal189$end(SpriteLoader.Preparations prep, CallbackInfo ci) {
        AtlasMirror.end();
        if (TextureAtlas.LOCATION_BLOCKS.equals(((TextureAtlas) (Object) this).location())) {
            PbrAtlas.onUpload(prep);
            metal189.mc1211.world.Rain.reload();
            metal189.mc1211.world.TextureMirror.clear();   // resources reloaded
        }
    }

    @Inject(method = "cycleAnimationFrames", at = @At("HEAD"))
    private void metal189$animBegin(CallbackInfo ci) { AtlasMirror.begin((TextureAtlas) (Object) this, 0, 0, 0); }

    @Inject(method = "cycleAnimationFrames", at = @At("TAIL"))
    private void metal189$animEnd(CallbackInfo ci) { AtlasMirror.end(); }
}
