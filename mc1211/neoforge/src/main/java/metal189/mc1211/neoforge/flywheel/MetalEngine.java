package metal189.mc1211.neoforge.flywheel;

import dev.engine_room.flywheel.api.backend.Engine;
import dev.engine_room.flywheel.api.backend.RenderContext;
import dev.engine_room.flywheel.api.task.Plan;
import dev.engine_room.flywheel.api.visualization.VisualizationContext;
import it.unimi.dsi.fastutil.longs.LongSet;
import java.util.List;
import net.minecraft.client.Camera;
import net.minecraft.core.SectionPos;
import net.minecraft.core.Vec3i;
import net.minecraft.world.level.LightLayer;

/**
 * A Flywheel engine around one of Flywheel's own: everything goes to it. Its drawing skips each
 * draw the engine already drew this frame (Capture.drawnByEngine, InstancedDrawMixin), so what the
 * engine cannot draw is still drawn by Flywheel.
 */
final class MetalEngine implements Engine {
    static volatile MetalEngine current;
    final Engine delegate;

    MetalEngine(Engine delegate) {
        this.delegate = delegate;
        current = this;
    }

    @Override
    public VisualizationContext createVisualizationContext() { return delegate.createVisualizationContext(); }

    @Override
    public Plan<RenderContext> createFramePlan() { return delegate.createFramePlan(); }

    @Override
    public Vec3i renderOrigin() { return delegate.renderOrigin(); }

    @Override
    public boolean updateRenderOrigin(Camera camera) { return delegate.updateRenderOrigin(camera); }

    @Override
    public void lightSections(LongSet sections) { delegate.lightSections(sections); }

    @Override
    public void onLightUpdate(SectionPos pos, LightLayer layer) { delegate.onLightUpdate(pos, layer); }

    @Override
    public void render(RenderContext context) { delegate.render(context); }

    @Override
    public void renderCrumbling(RenderContext context, List<CrumblingBlock> blocks) { delegate.renderCrumbling(context, blocks); }

    @Override
    public void delete() {
        if (current == this) current = null;
        delegate.delete();
    }
}
