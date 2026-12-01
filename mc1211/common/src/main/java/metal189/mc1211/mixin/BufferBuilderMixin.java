package metal189.mc1211.mixin;

import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.MeshData;
import it.unimi.dsi.fastutil.ints.IntArrayList;
import metal189.mc1211.world.MeshStates;
import metal189.mc1211.world.Terrain;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** During section compiles: the block state of each vertex, handed on with the mesh (MeshStates). */
@Mixin(BufferBuilder.class)
public class BufferBuilderMixin {
    @Unique
    private IntArrayList metal189$states;

    @Inject(method = "beginVertex", at = @At("RETURN"))
    private void metal189$vertex(CallbackInfoReturnable<Long> cir) {
        int s = Terrain.currentState();
        if (s == -1 && this.metal189$states == null) return;
        if (this.metal189$states == null) this.metal189$states = new IntArrayList(4096);
        this.metal189$states.add(s);
    }

    @Inject(method = "build", at = @At("RETURN"))
    private void metal189$built(CallbackInfoReturnable<MeshData> cir) {
        if (this.metal189$states != null && cir.getReturnValue() != null && Terrain.compiling()) {
            MeshStates.put(cir.getReturnValue(), this.metal189$states.toIntArray());
        }
        this.metal189$states = null;
    }
}
