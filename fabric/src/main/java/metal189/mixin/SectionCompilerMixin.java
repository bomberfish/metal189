package metal189.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import metal189.world.Terrain;
import net.minecraft.client.renderer.block.BlockQuadOutput;
import net.minecraft.client.renderer.block.FluidRenderer;
import net.minecraft.client.renderer.block.ModelBlockRenderer;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.chunk.RenderSectionRegion;
import net.minecraft.client.renderer.SectionBufferBuilderPack;
import net.minecraft.client.renderer.chunk.SectionCompiler;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.client.renderer.block.BlockAndTintGetter;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.material.FluidState;
import com.mojang.blaze3d.vertex.VertexSorting;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Section meshes for the engine: which block every vertex belongs to, and the finished meshes (Terrain). */
@Mixin(SectionCompiler.class)
public class SectionCompilerMixin {
    @Inject(method = "compile", at = @At("HEAD"))
    private void metal189$begin(SectionPos sectionPos, RenderSectionRegion region, VertexSorting sorting, SectionBufferBuilderPack builders,
                                CallbackInfoReturnable<SectionCompiler.Results> cir) {
        Terrain.beginCompile();
    }

    @Inject(method = "compile", at = @At("RETURN"))
    private void metal189$end(SectionPos sectionPos, RenderSectionRegion region, VertexSorting sorting, SectionBufferBuilderPack builders,
                              CallbackInfoReturnable<SectionCompiler.Results> cir) {
        if (Terrain.compiling()) Terrain.endCompile(sectionPos, cir.getReturnValue().renderedLayers, metal189.world.MeshStates.take());
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/block/ModelBlockRenderer;tesselateBlock(Lnet/minecraft/client/renderer/block/BlockQuadOutput;FFFLnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/client/renderer/block/dispatch/BlockStateModel;J)V"))
    private void metal189$block(ModelBlockRenderer renderer, BlockQuadOutput output, float x, float y, float z, BlockAndTintGetter level, BlockPos pos,
                                BlockState state, BlockStateModel model, long seed, Operation<Void> original) {
        if (Terrain.compiling()) {
            Block b = state.getBlock();
            boolean tinted = b instanceof StainedGlassBlock || b instanceof StainedGlassPaneBlock || b == Blocks.ICE || b == Blocks.SLIME_BLOCK
                || b == Blocks.HONEY_BLOCK || b == Blocks.NETHER_PORTAL || (b instanceof HalfTransparentBlock && b != Blocks.GLASS);
            Terrain.block(Block.getId(state), pos.getX(), pos.getY(), pos.getZ(), state.isSolidRender(), state.getLightEmission() > 0, tinted);
        }
        original.call(renderer, output, x, y, z, level, pos, state, model, seed);
        Terrain.blockDone();
    }

    @WrapOperation(method = "compile", at = @At(value = "INVOKE",
        target = "Lnet/minecraft/client/renderer/block/FluidRenderer;tesselate(Lnet/minecraft/client/renderer/block/BlockAndTintGetter;Lnet/minecraft/core/BlockPos;Lnet/minecraft/client/renderer/block/FluidRenderer$Output;Lnet/minecraft/world/level/block/state/BlockState;Lnet/minecraft/world/level/material/FluidState;)V"))
    private void metal189$fluid(FluidRenderer renderer, BlockAndTintGetter level, BlockPos pos, FluidRenderer.Output output, BlockState state,
                                FluidState fluid, Operation<Void> original) {
        if (Terrain.compiling()) {
            BlockState legacy = fluid.createLegacyBlock();
            Terrain.block(Block.getId(legacy), pos.getX(), pos.getY(), pos.getZ(), false, legacy.getLightEmission() > 0, false);
        }
        original.call(renderer, level, pos, output, state, fluid);
        Terrain.blockDone();
    }
}
