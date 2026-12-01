package metal189.mc1211.neoforge.flywheel.mixin;

import dev.engine_room.flywheel.backend.engine.embed.EmbeddedEnvironment;
import org.joml.Matrix4f;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** A visual embedding's own pose and its parent (contraptions place their contents with these). */
@Mixin(value = EmbeddedEnvironment.class, remap = false)
public interface EmbeddedEnvironmentAccessor {
    @Accessor("pose")
    Matrix4f metal189$pose();

    @Accessor("parent")
    EmbeddedEnvironment metal189$parent();
}
