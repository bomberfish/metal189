package metal189.mc1211.mixin;

import com.mojang.blaze3d.platform.NativeImage;
import metal189.mc1211.world.AtlasMirror;
import net.minecraft.client.renderer.texture.SpriteContents;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** What a sprite uploads into the block atlas (first frames, animation frames) goes to the engine's copy too. */
@Mixin(SpriteContents.class)
public class SpriteContentsMixin {
    @Shadow
    @Final
    int width;
    @Shadow
    @Final
    int height;

    @Inject(method = "upload", at = @At("HEAD"))
    private void metal189$mirror(int x, int y, int frameX, int frameY, NativeImage[] images, CallbackInfo ci) {
        AtlasMirror.upload(x, y, frameX, frameY, this.width, this.height, images);
    }
}
