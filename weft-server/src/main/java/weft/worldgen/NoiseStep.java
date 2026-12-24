package weft.worldgen;

import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.NoiseSettings;

/**
 * Another way to compute what {@code NoiseBasedChunkGenerator.doFill} computes for one world, with the same result to the last bit. {@link NoiseSteps}
 * chooses one per world; where it finds none, Paper's code runs. One object serves all generation threads at the same time, so whatever it writes into
 * while it works is per thread, and it keeps no chunk.
 */
public interface NoiseStep {

    /**
     * Blocks and counts of the sections, the heightmaps OCEAN_FLOOR_WG and WORLD_SURFACE_WG and the marks for fluids, for a chunk whose sections are
     * empty. The sections are acquired by the caller. The answer is kept in the chunk for the steps after this one.
     * Null, with the chunk untouched, if something went wrong: then the original does it.
     */
    @Nullable
    InChunk fill(ChunkAccess chunk, Beardifier beard);

    /** For the steps after this one, if the chunk came from disk in between or a plugin made its blocks. */
    InChunk inChunk(ChunkAccess chunk);

    /** False while an A/B test has it switched off. */
    default boolean on() {
        return true;
    }

    /** Whether a chunk of this world has the height that this step works with. */
    default boolean fits(final ChunkAccess chunk, final NoiseSettings noise) {
        return chunk.getMinY() == noise.minY() && chunk.getHeight() == noise.height();
    }

    /** True if the climate of a cell of 4x4x4 blocks is the same with and without the caches of a NoiseChunk: then the biome step does not make one. */
    default boolean plainClimate() {
        return false;
    }

    /** With {@link #plainClimate}: a sampler that knows the climate of the columns of this chunk already, and gives the same answers everywhere. */
    default Climate.Sampler climate(final ChunkAccess chunk, final Climate.Sampler sampler) {
        return sampler;
    }

    int UNKNOWN = Integer.MAX_VALUE;

    /** What getBaseHeight finds, no structures: the height above the highest block that passes, or the lowest height. {@link #UNKNOWN} if the original has to do it. */
    default int baseHeight(final int x, final int z, final Predicate<BlockState> stop) {
        return UNKNOWN;
    }

    /** What the surface rules and the carvers ask the NoiseChunk for. Used by one thread at a time, but not always by the same one. */
    interface InChunk {
        /** NoiseChunk.preliminarySurfaceLevel */
        int preliminarySurfaceLevel(int x, int z);

        /** NoiseChunk.aquifer */
        @Nullable
        Aquifer aquifer();

        /** After the carvers: nobody asks any more. */
        default void done() {
        }
    }
}
