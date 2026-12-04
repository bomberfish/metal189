package metal189.mixin;

import java.util.List;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group")
public interface RenderGroupAccessor {
    @Accessor("draws")
    List<StagedVertexBuffer.Draw> metal189$draws();

    @Accessor("drawRenderTypes")
    List<PreparedRenderType> metal189$drawRenderTypes();
}
