package weft.world;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.GameRules;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.AbstractCauldronBlock;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.material.Fluids;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * While it does not rain, {@link ServerLevel#tickPrecipitation} can only freeze water, and {@code Biome.shouldFreeze}
 * demands a water source on top of the column. Looking at that block first saves the biome lookup (noise over eight
 * corners) for nearly every column. Everything asked here is a read, so the order of the conditions does not matter.
 */
public final class Precipitation {

    private static final Switch SWITCH = Switch.of("precipitation", true);

    private Precipitation() {
    }

    /** Whether {@code tickPrecipitation(pos)} would do nothing. {@code false} means "run it and see". */
    public static boolean nothingToDo(final ServerLevel level, final BlockPos pos) {
        if (!SWITCH.on() || level.isRaining() || mayFreeze(level, pos.getX(), pos.getZ())) {
            return false;
        }
        if (Weft.VERIFY) {
            final BlockPos above = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos);
            Verify.check("precipitation", !level.getBiome(above).value().shouldFreeze(level, above.below()), () -> "froze at " + above);
        }
        return true;
    }

    /** The same with rain, but without the fast path: true proves that {@code tickPrecipitation(pos)} would do nothing. For any thread of a {@link ChunkPreview}. */
    static boolean doesNothing(final ServerLevel level, final BlockPos pos) {
        if (nothingToDo(level, pos)) {
            return true;
        }
        final BlockPos above = level.getHeightmapPos(Heightmap.Types.MOTION_BLOCKING, pos);
        final BlockPos below = above.below();
        final Biome biome = level.getBiome(above).value();
        if (biome.shouldFreeze(level, below)) {
            return false;
        }
        if (!level.isRaining()) {
            return true;
        }
        final int maxLayers = level.getGameRules().getInt(GameRules.RULE_SNOW_ACCUMULATION_HEIGHT);
        if (maxLayers > 0 && biome.shouldSnow(level, above)) {
            final BlockState state = level.getBlockState(above);
            if (!state.is(Blocks.SNOW) || state.getValue(SnowLayerBlock.LAYERS) < Math.min(maxLayers, 8)) {
                return false;
            }
        }
        // no other block looks at the rain, and cauldrons draw from the random generator of the level
        return !(level.getBlockState(below).getBlock() instanceof AbstractCauldronBlock);
    }

    private static boolean mayFreeze(final ServerLevel level, final int x, final int z) {
        // Level.getHeight and Level.getBlockState have special answers for these
        if (level.captureTreeGeneration || x < -30000000 || z < -30000000 || x >= 30000000 || z >= 30000000) {
            return true;
        }
        final LevelChunk chunk = level.weft$chunk(x >> 4, z >> 4);
        if (chunk == null) {
            return true;
        }
        final int y = chunk.getHeight(Heightmap.Types.MOTION_BLOCKING, x & 15, z & 15);
        if (!level.isInsideBuildHeight(y)) {
            return false;
        }
        final BlockState state = chunk.getBlockStateFinal(x, y, z);
        return state.getFluidState().getType() == Fluids.WATER && state.getBlock() instanceof LiquidBlock;
    }
}
