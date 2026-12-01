package metal189.mc1211.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import metal189.mc1211.world.Terrain;
import net.minecraft.client.renderer.block.BlockRenderDispatcher;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.BlockAndTintGetter;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** In metal189's own section compiles (Mesher): which block each vertex belongs to (Terrain, BufferBuilderMixin). */
@Mixin(SectionCompiler.class)
public class SectionCompilerMixin {
    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/block/BlockRenderDispatcher;renderBatched(Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/BlockAndTintGetter;Lcom/mojang/blaze3d/vertex/PoseStack;Lcom/mojang/blaze3d/vertex/VertexConsumer;ZLnet/minecraft/util/RandomSource;)V"))
    private void metal189$block(BlockRenderDispatcher dispatcher, BlockState state, BlockPos pos, BlockAndTintGetter level, PoseStack pose,
                                VertexConsumer consumer, boolean checkSides, RandomSource random, Operation<Void> original) {
        Terrain.block(state, level, pos);
        try {
            original.call(dispatcher, state, pos, level, pose, consumer, checkSides, random);
        } finally {
            Terrain.blockDone();
        }
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/block/BlockRenderDispatcher;renderLiquid(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/BlockAndTintGetter;Lcom/mojang/blaze3d/vertex/VertexConsumer;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V"))
    private void metal189$fluid(BlockRenderDispatcher dispatcher, BlockPos pos, BlockAndTintGetter level, VertexConsumer consumer,
                                BlockState state, FluidState fluid, Operation<Void> original) {
        Terrain.block(fluid.createLegacyBlock(), null, pos);
        try {
            original.call(dispatcher, pos, level, consumer, state, fluid);
        } finally {
            Terrain.blockDone();
        }
    }
}
