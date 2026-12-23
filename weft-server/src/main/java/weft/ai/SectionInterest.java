package weft.ai;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.GlobalPalette;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import weft.Verify;
import weft.Weft;

/**
 * Which kinds of block a chunk section can hold, one bit per kind. A clear bit proves that no such block is in the
 * section, a set bit proves nothing. This answers most searches of the AI ("is there a bed within 8 blocks?") with a
 * few masks instead of thousands of block reads.
 *
 * <p>The mask is read from the palette, and no write has to be hooked: a state that is new to the section either makes
 * the palette longer or replaces the {@code Data}, and entries never go away. That also holds for plugins that write to
 * {@code section.states} or replace its {@code data}.</p>
 *
 * @param data       the storage the mask was computed from
 * @param size       the length of its palette at that time
 * @param generation {@link StateFacts#tagGeneration()} at that time
 * @param mask       the bits
 */
public record SectionInterest(PalettedContainer.Data<BlockState> data, int size, int generation, long mask) {

    /** The path type is one that makes its neighbours dangerous, see {@code WalkNodeEvaluator.checkNeighbourBlocks}. */
    public static final long PATH_DANGER = 1L;
    public static final long AIR = 1L << 1;
    /** A chest, a furnace or a bed. */
    public static final long CAT_SIT = 1L << 2;
    public static final long BED = 1L << 3;
    public static final long FARMLAND = 1L << 4;
    /** The block water or lava. Waterlogged blocks do not count. */
    public static final long WATER_BLOCK = 1L << 5;
    public static final long LAVA_BLOCK = 1L << 6;
    public static final long SAND = 1L << 7;
    /** Berries that a fox can pick. */
    public static final long BERRIES = 1L << 8;
    public static final long HOGLIN_REPELLENT = 1L << 9;
    public static final long PIGLIN_REPELLENT = 1L << 10;
    public static final long BEE_FLOWER = 1L << 11;
    public static final long TURTLE_EGG = 1L << 12;
    /** The tag of rails, which is all that some lookups of minecarts ask for. */
    public static final long RAILS = 1L << 13;
    /** No block has this bit. For searches that cannot succeed but would load missing chunks. */
    public static final long NOTHING = 1L << 14;
    private static final long ALL = ~NOTHING;

    public enum Answer {
        /** All chunks are loaded and no such block is in the box. */
        NONE,
        /** The original search has to decide. */
        MAYBE,
        /** No such block in the chunks that are loaded, but some are not. */
        NOT_LOADED
    }

    private static int hits; // main thread only, only for the verify mode

    public static long mask(final LevelChunkSection section) {
        if (section.hasOnlyAir()) {
            return AIR; // LevelChunk.getBlockState answers air too, without a look at the storage
        }
        if (!section.weft$plain) {
            return ALL;
        }
        final PalettedContainer.Data<BlockState> data = section.states.data;
        final int size = data.palette().getSize();
        final SectionInterest cached = section.weft$interest;
        if (cached != null && cached.data == data && cached.size == size && cached.generation == StateFacts.tagGeneration()) {
            if (Weft.VERIFY && (++hits & 255) == 0) {
                verify(section, cached.mask);
            }
            return cached.mask;
        }
        final int generation = StateFacts.tagGeneration(); // before the tags are read
        final long mask = compute(data.palette(), size);
        section.weft$interest = new SectionInterest(data, size, generation, mask);
        return mask;
    }

    private static long compute(final Palette<BlockState> palette, final int size) {
        if (palette instanceof GlobalPalette) {
            return ALL;
        }
        long mask = 0L;
        try {
            for (int id = 0; id < size; ++id) {
                mask |= StateFacts.of(palette.valueFor(id)).interest();
            }
        } catch (final IllegalStateException uninitialized) {
            return ALL; // a single value palette before it got its value
        }
        return mask;
    }

    private static void verify(final LevelChunkSection section, final long mask) {
        long real = 0L;
        for (int index = 0; index < LevelChunkSection.SECTION_SIZE; ++index) {
            real |= StateFacts.of(section.states.get(index)).interest();
        }
        final long found = real;
        Verify.check("section.interest", (found & ~mask) == 0L, () -> "mask " + Long.toHexString(mask) + ", blocks " + Long.toHexString(found));
    }

    /** Whether a block with one of the bits can be in the box (all bounds are inclusive block coordinates). Never loads a chunk. */
    public static Answer search(
        final ServerLevel level, final int minX, final int minY, final int minZ, final int maxX, final int maxY, final int maxZ, final long bits
    ) {
        if ((bits & AIR) != 0L && (minY < level.getMinY() || maxY > level.getMaxY())) {
            return Answer.MAYBE; // everything outside the world reads as air
        }
        final int minSection = Math.max(minY >> 4, level.getMinSectionY()) - level.getMinSectionY();
        final int maxSection = Math.min(maxY >> 4, level.getMaxSectionY()) - level.getMinSectionY();
        Answer answer = Answer.NONE;
        for (int chunkZ = minZ >> 4; chunkZ <= maxZ >> 4; ++chunkZ) {
            for (int chunkX = minX >> 4; chunkX <= maxX >> 4; ++chunkX) {
                final LevelChunk chunk = level.weft$chunk(chunkX, chunkZ);
                if (chunk == null) {
                    answer = Answer.NOT_LOADED;
                    continue;
                }
                final LevelChunkSection[] sections = chunk.getSections();
                for (int section = minSection; section <= maxSection; ++section) {
                    if ((mask(sections[section]) & bits) != 0L) {
                        return Answer.MAYBE;
                    }
                }
            }
        }
        return answer;
    }
}
