package metal189.mixin;

import metal189.world.Terrain;
import net.minecraft.client.renderer.chunk.SectionRenderDispatcher;
import net.minecraft.core.SectionPos;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** A section slot moving to another position leaves the engine's terrain at the old one empty. */
@Mixin(SectionRenderDispatcher.RenderSection.class)
public class RenderSectionMixin {
    @Shadow
    private volatile long sectionNode;

    @Inject(method = "setSectionNode", at = @At("HEAD"))
    private void metal189$move(long node, CallbackInfo ci) {
        if (this.sectionNode != SectionPos.asLong(-1, -1, -1) && this.sectionNode != node) Terrain.moved(this.sectionNode);
    }
}
