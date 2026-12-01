package metal189.mc1211.neoforge.flywheel.mixin;

import dev.engine_room.flywheel.backend.engine.BaseInstancer;
import dev.engine_room.flywheel.backend.util.AtomicBitSet;
import java.util.ArrayList;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** An instancer's live instances (Flywheel present only: metal189.flywheel.mixins.json is optional). */
@Mixin(value = BaseInstancer.class, remap = false)
public interface BaseInstancerAccessor {
    @Accessor("instances")
    ArrayList<?> metal189$instances();

    @Accessor("deleted")
    AtomicBitSet metal189$deleted();

    @Accessor("lock")
    Object metal189$lock();
}
