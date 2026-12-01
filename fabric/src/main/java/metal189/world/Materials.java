package metal189.world;

import java.lang.foreign.Arena;
import java.lang.foreign.MemorySegment;
import java.lang.foreign.ValueLayout;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import metal189.config.Config;
import metal189.engine.Eng;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.block.BlockStateModelSet;
import net.minecraft.client.renderer.block.dispatch.BlockStateModel;
import net.minecraft.client.renderer.block.dispatch.BlockStateModelPart;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.core.Direction;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.DoublePlantBlock;
import net.minecraft.world.level.block.HalfTransparentBlock;
import net.minecraft.world.level.block.IronBarsBlock;
import net.minecraft.world.level.block.LeavesBlock;
import net.minecraft.world.level.block.LilyPadBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.StainedGlassBlock;
import net.minecraft.world.level.block.StainedGlassPaneBlock;
import net.minecraft.world.level.block.TintedGlassBlock;
import net.minecraft.world.level.block.TransparentBlock;
import net.minecraft.world.level.block.VegetationBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.level.block.state.properties.DoubleBlockHalf;

/**
 * Per block-state material classification for the advanced pipeline, indexed by Block.getId
 * (the id stamped into terrain vertices). The same ids as the 1.8.9 mod: 0 default, 1
 * leaves/vines, 2 water, 3 emissive, 4 metal, 5 glass, 6 lava, (7 entities), 8 plant, 9 double
 * plant lower half, 10 double plant upper half.
 *
 * Also the block light sources (light colour table: what ray-traced block light and coloured
 * block light take as lights). With a resource pack's PBR materials and Emissive Textures Give
 * Light on, they follow the pack's emissive textures: light sources take the colour of what
 * glows in their textures, and blocks whose textures glow without giving vanilla light (an
 * emissive ore) give a little, by how much of them glows.
 */
public final class Materials {
    private Materials() {}

    private static final int SIZE = 65536;
    private static int builtKey = Integer.MIN_VALUE;
    private static final byte[] PACK_LIGHT = new byte[SIZE];   // light level the pack's emissive textures give, per state

    /** Builds the tables again when resource packs or the settings they depend on changed. */
    public static void upload() {
        int key = Objects.hash(PbrAtlas.generation(), Config.pbr, Config.pbrFormat, Config.pbrEmissiveLight);
        if (key == builtKey) return;
        builtKey = key;
        boolean pack = Config.pbr && Config.pbrEmissiveLight && PbrAtlas.active();
        BlockStateModelSet models = pack ? Minecraft.getInstance().getModelManager().getBlockStateModelSet() : null;
        Map<BlockStateModel, float[]> perModel = new IdentityHashMap<>();
        java.util.Arrays.fill(PACK_LIGHT, (byte) 0);
        int lit = 0;
        try (Arena a = Arena.ofConfined()) {
            MemorySegment mat = a.allocate(SIZE), emi = a.allocate(SIZE), col = a.allocate(SIZE * 4L);
            for (Block b : BuiltInRegistries.BLOCK) {
                float[] table = lightColor(b);
                for (BlockState state : b.getStateDefinition().getPossibleStates()) {
                    int id = Block.getId(state);
                    if (id < 0 || id >= SIZE) continue;
                    int light = state.getLightEmission();
                    int e = light > 0 ? Math.min(255, light * 17) : 0;
                    mat.set(ValueLayout.JAVA_BYTE, id, (byte) classify(b, state));
                    emi.set(ValueLayout.JAVA_BYTE, id, (byte) e);
                    float[] c = table;
                    int level = light;
                    float[] glow = models != null ? perModel.computeIfAbsent(models.get(state), Materials::glow) : null;
                    if (glow != null) {
                        c = glow;
                        // without vanilla light: a level by how much of the block glows (an
                        // ore with a tenth of its texels glowing fully: about 6), at most 12
                        if (light == 0) level = Math.min(12, Math.round((float) Math.sqrt(glow[3]) * 20f));
                        if (level > 0) {
                            PACK_LIGHT[id] = (byte) level;
                            lit++;
                        }
                    }
                    if (level > 0) {
                        long o = id * 4L;
                        for (int k = 0; k < 3; k++) col.set(ValueLayout.JAVA_BYTE, o + k, (byte) Math.round(c[k] * 255));
                        col.set(ValueLayout.JAVA_BYTE, o + 3, (byte) Math.min(255, level * 17));
                    }
                }
            }
            Eng.setTables(mat, emi, col);
        }
        if (pack) metal189.backend.Mtl.LOG.info("metal189: block light from emissive textures for {} block states", lit);
    }

    /** The light level a state gives with the pack's emissive textures (0: as vanilla). */
    public static int packLight(BlockState state) {
        int id = Block.getId(state);
        return id >= 0 && id < SIZE ? PACK_LIGHT[id] : 0;
    }

    /**
     * What a model's emissive texels give, over its quads: {r, g, b (brightest channel 1),
     * mean emission}, or null when nothing in it glows.
     */
    private static float[] glow(BlockStateModel model) {
        List<BlockStateModelPart> parts = new ArrayList<>();
        model.collectParts(RandomSource.create(42L), parts);
        boolean seus = Config.pbrFormat == 1;
        double e = 0, r = 0, g = 0, bl = 0;
        int quads = 0;
        for (BlockStateModelPart part : parts)
            for (int d = -1; d < 6; d++)
                for (BakedQuad q : part.getQuads(d < 0 ? null : Direction.from3DDataValue(d))) {
                    quads++;
                    float[] st = PbrAtlas.emissive(q.materialInfo().sprite().contents().name());
                    if (st == null) continue;
                    int o = seus ? 4 : 0;
                    e += st[o];
                    r += st[o] * st[o + 1];
                    g += st[o] * st[o + 2];
                    bl += st[o] * st[o + 3];
                }
        if (quads == 0 || e <= 1e-4) return null;
        double m = Math.max(r, Math.max(g, bl));
        if (m <= 0) return null;
        return new float[] {(float) (r / m), (float) (g / m), (float) (bl / m), (float) (e / quads)};
    }

    /** Colour of a block's light relative to torchlight, for coloured block light. */
    private static float[] lightColor(Block b) {
        if (b == Blocks.REDSTONE_TORCH || b == Blocks.REDSTONE_WALL_TORCH || b == Blocks.REDSTONE_ORE || b == Blocks.DEEPSLATE_REDSTONE_ORE
                || b == Blocks.REPEATER || b == Blocks.COMPARATOR) return new float[] {1f, 0.12f, 0.06f};
        if (b == Blocks.SOUL_TORCH || b == Blocks.SOUL_WALL_TORCH || b == Blocks.SOUL_LANTERN || b == Blocks.SOUL_FIRE
                || b == Blocks.SOUL_CAMPFIRE) return new float[] {0.35f, 0.85f, 1f};
        if (b == Blocks.SEA_LANTERN || b == Blocks.CONDUIT) return new float[] {0.4f, 0.66f, 1f};
        if (b == Blocks.BEACON) return new float[] {0.45f, 0.72f, 1f};
        if (b == Blocks.NETHER_PORTAL) return new float[] {0.55f, 0.18f, 1f};
        if (b == Blocks.END_PORTAL || b == Blocks.END_GATEWAY || b == Blocks.END_PORTAL_FRAME) return new float[] {0.3f, 0.8f, 0.7f};
        if (b == Blocks.ENDER_CHEST) return new float[] {0.3f, 0.72f, 0.66f};
        if (b == Blocks.AMETHYST_CLUSTER || b == Blocks.LARGE_AMETHYST_BUD || b == Blocks.MEDIUM_AMETHYST_BUD) return new float[] {0.75f, 0.45f, 1f};
        if (b == Blocks.LAVA || b == Blocks.MAGMA_BLOCK) return new float[] {1f, 0.55f, 0.28f};
        if (b == Blocks.FIRE || b == Blocks.CAMPFIRE) return new float[] {1f, 0.72f, 0.45f};
        if (b == Blocks.GLOWSTONE || b == Blocks.SHROOMLIGHT) return new float[] {1f, 0.9f, 0.68f};
        if (b == Blocks.OCHRE_FROGLIGHT) return new float[] {1f, 0.85f, 0.45f};
        if (b == Blocks.VERDANT_FROGLIGHT) return new float[] {0.6f, 1f, 0.55f};
        if (b == Blocks.PEARLESCENT_FROGLIGHT) return new float[] {1f, 0.7f, 0.95f};
        if (b == Blocks.GLOW_LICHEN || b == Blocks.CAVE_VINES) return new float[] {1f, 0.85f, 0.55f};
        if (b == Blocks.CRYING_OBSIDIAN) return new float[] {0.6f, 0.2f, 1f};
        if (b == Blocks.JACK_O_LANTERN || b == Blocks.FURNACE || b == Blocks.SMOKER || b == Blocks.BLAST_FURNACE) return new float[] {1f, 0.82f, 0.55f};
        if (b == Blocks.REDSTONE_LAMP) return new float[] {1f, 0.9f, 0.72f};
        return new float[] {1f, 1f, 1f};
    }

    private static int classify(Block b, BlockState state) {
        if (b instanceof LiquidBlock) return b == Blocks.WATER ? 2 : 6;
        if (b == Blocks.LAVA || b == Blocks.MAGMA_BLOCK) return 6;
        if (b instanceof DoublePlantBlock && state.hasProperty(BlockStateProperties.DOUBLE_BLOCK_HALF))
            return state.getValue(BlockStateProperties.DOUBLE_BLOCK_HALF) == DoubleBlockHalf.UPPER ? 10 : 9;
        if (b instanceof LilyPadBlock) return 0;
        if (b instanceof LeavesBlock || b instanceof VineBlock) return 1;
        if (b instanceof VegetationBlock) return 8;
        if (b instanceof StainedGlassBlock || b instanceof StainedGlassPaneBlock || b instanceof TintedGlassBlock || b instanceof TransparentBlock
                || b instanceof IronBarsBlock || b instanceof HalfTransparentBlock) return 5;
        if (b == Blocks.IRON_BLOCK || b == Blocks.GOLD_BLOCK || b == Blocks.DIAMOND_BLOCK || b == Blocks.EMERALD_BLOCK
                || b == Blocks.NETHERITE_BLOCK || b == Blocks.IRON_BARS || b == Blocks.RAIL
                || b == Blocks.POWERED_RAIL || b == Blocks.ACTIVATOR_RAIL || b == Blocks.DETECTOR_RAIL || b == Blocks.CAULDRON
                || b == Blocks.HOPPER || b == Blocks.ANVIL || b == Blocks.IRON_CHAIN || b == Blocks.LANTERN) return 4;
        if (state.getLightEmission() > 0) return 3;
        return 0;
    }
}
