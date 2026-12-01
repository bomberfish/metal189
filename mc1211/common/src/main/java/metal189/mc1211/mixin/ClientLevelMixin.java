package metal189.mc1211.mixin;

import metal189.mc1211.world.Mesher;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * What changes the terrain, for metal189's own meshing (Mesher), from the level itself rather
 * than Minecraft's chunk renderer (which Sodium and the like replace): block changes, light
 * updates (setSectionDirtyWithNeighbors), unloaded chunks.
 */
@Mixin(ClientLevel.class)
public class ClientLevelMixin {
    @Inject(method = "setSectionDirtyWithNeighbors", at = @At("HEAD"))
    private void metal189$section(int x, int y, int z, CallbackInfo ci) { Mesher.dirtyWithNeighbors(x, y, z); }

    @Inject(method = "setBlocksDirty", at = @At("HEAD"))
    private void metal189$blocks(BlockPos pos, BlockState old, BlockState now, CallbackInfo ci) { Mesher.dirtyBlock(pos); }

    @Inject(method = "sendBlockUpdated", at = @At("HEAD"))
    private void metal189$block(BlockPos pos, BlockState old, BlockState now, int flags, CallbackInfo ci) { Mesher.dirtyBlock(pos); }

    @Inject(method = "unload", at = @At("HEAD"))
    private void metal189$unload(LevelChunk chunk, CallbackInfo ci) { Mesher.unloadChunk(chunk.getPos()); }
}
