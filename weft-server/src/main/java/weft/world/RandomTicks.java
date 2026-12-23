package weft.world;

import ca.spottedleaf.moonrise.common.PlatformHooks;
import ca.spottedleaf.moonrise.common.list.ShortList;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.BambooStalkBlock;
import net.minecraft.world.level.block.BuddingAmethystBlock;
import net.minecraft.world.level.block.GrassBlock;
import net.minecraft.world.level.block.IceBlock;
import net.minecraft.world.level.block.KelpBlock;
import net.minecraft.world.level.block.LiquidBlock;
import net.minecraft.world.level.block.MyceliumBlock;
import net.minecraft.world.level.block.PointedDripstoneBlock;
import net.minecraft.world.level.block.SnowLayerBlock;
import net.minecraft.world.level.block.VineBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.level.material.LavaFluid;
import weft.Switch;
import weft.Verify;
import weft.Weft;
import weft.engine.WeftAbort;

/**
 * Random ticks and ice/snow rolls of one world.
 *
 * <p>Paper rolls {@code randomTickSpeed} dice for every chunk section that holds ticking blocks and as many for ice and
 * snow. Nearly all of them fail. {@link Hazard} draws instead how much risk passes until the next success. A chunk
 * keeps the total risk of its rolls, so a chunk without a success costs one subtraction. The successes have the same
 * distribution as with dice, only the random numbers differ. The random source belongs to the world and to nobody else.</p>
 *
 * <p>With {@link #MASK} alone the dice are the same as Paper's, but only sections with ticking blocks are looked at.</p>
 */
public final class RandomTicks {

    public static final Switch HAZARD = Switch.of("randomTickHazard", true);
    public static final Switch MASK = Switch.of("randomTickMask", true);

    /** {@link #perSection} for the possible numbers of ticking blocks. */
    private static final double[] PER_SECTION = new double[LevelChunkSection.SECTION_SIZE + 1];
    static final double ICE = Hazard.of(1.0 / 48.0);

    static {
        for (int blocks = 0; blocks < PER_SECTION.length; blocks++) {
            PER_SECTION[blocks] = Hazard.of(blocks / (double)LevelChunkSection.SECTION_SIZE);
        }
    }

    private final ServerLevel level;
    private final RandomSource random;
    private final Hazard hazard;
    // verify only
    private double expected;
    private long successes;
    private int chunks;

    public RandomTicks(final ServerLevel level, final RandomSource random) {
        this.level = level;
        this.random = random;
        this.hazard = new Hazard(random);
    }

    /** The risk of one roll on a section, infinite if all blocks tick: such a roll never fails. */
    public static double perSection(final int tickingBlocks) {
        return PER_SECTION[tickingBlocks];
    }

    /** Everything Paper's tickChunk does after thunder. */
    public void tick(final LevelChunk chunk, final int speed, final boolean iceAndSnow) {
        if (speed <= 0) {
            return;
        }
        this.refresh(chunk);
        if (Weft.VERIFY) {
            this.verifyRate(chunk, speed, iceAndSnow ? ICE : 0.0);
        }
        if (!this.hazard.passes((chunk.weft$randomTickHazard + (iceAndSnow ? ICE : 0.0)) * speed)) {
            this.walk(chunk, speed, 0.0, iceAndSnow ? ICE : 0.0, 0);
        }
    }

    private static BlockPos position(final LevelChunk chunk, final int sectionIndex, final int location) {
        return new BlockPos(
            (location & 15) | chunk.locX << 4,
            (location >>> 8) | chunk.getSectionYFromSectionIndex(sectionIndex) << 4,
            ((location >>> 4) & 15) | chunk.locZ << 4
        );
    }

    /** Takes the rolls that succeed. */
    interface Rolls {
        /** @param roll its number, see {@link #walk} */
        void add(int row, int roll);
    }

    RandomSource random() {
        return this.random;
    }

    Hazard hazard() {
        return this.hazard;
    }

    /**
     * Makes the rolls of a chunk: roll 0 for lightning, one per {@code speed} for ice and snow, and then as many for each section.
     *
     * @param thunder the risk that lightning strikes
     * @param ice     the risk of one roll for ice and snow
     * @param first   the rolls before this one are done
     */
    void walk(final LevelChunk chunk, final int speed, final double thunder, final double ice, final int first) {
        if (first == 0 && this.hazard.hits(thunder)) {
            this.strike(chunk);
        }
        if (speed <= 0) {
            return;
        }
        for (int i = Math.max(first - 1, 0); i < speed && ice != 0.0; i++) {
            if (this.hazard.hits(ice)) {
                this.freeze(chunk);
            }
        }
        final int firstOfBlocks = Math.max(first - 1 - speed, 0);
        final LevelChunkSection[] sections = chunk.getSections();
        for (int index = firstOfBlocks / speed; index < sections.length; index++) {
            final LevelChunkSection section = sections[index];
            if (!this.mayTick(chunk, index) || !section.isRandomlyTickingBlocks()) {
                continue;
            }
            for (int i = Math.max(firstOfBlocks - index * speed, 0); i < speed; i++) {
                final int size = section.weft$ticks(); // a tick can change it
                if (this.hazard.hits(PER_SECTION[size])) {
                    this.tickBlock(chunk, index, section, section.weft$tick(this.random.nextInt(size)), this.random);
                }
            }
        }
    }

    void strike(final LevelChunk chunk) {
        ChunkPreview.pauseReaders();
        this.level.weft$lightning(chunk.locX << 4, chunk.locZ << 4);
    }

    void freeze(final LevelChunk chunk) {
        this.successes++;
        this.level.tickPrecipitation(this.level.getBlockRandomPos(chunk.locX << 4, 0, chunk.locZ << 4, 15));
    }

    /** ServerLevel.optimiseRandomTick with the same dice in the same order. A section without ticking blocks rolls none. */
    public void tickMasked(final LevelChunk chunk, final int speed) {
        this.refresh(chunk);
        final boolean counted = !LiveTicks.SWITCH.enabled(); // else the chunk may have counted only the live ones
        if (counted && chunk.weft$randomTickSections == 0L) {
            return;
        }
        final LevelChunkSection[] sections = chunk.getSections();
        for (int index = 0; index < sections.length; index++) {
            final LevelChunkSection section = sections[index];
            if (counted && !this.mayTick(chunk, index) || !section.isRandomlyTickingBlocks()) {
                continue;
            }
            final ShortList blocks = section.moonrise$getTickingBlockList();
            for (int i = 0; i < speed; i++) {
                final int roll = this.random.nextInt() & (LevelChunkSection.SECTION_SIZE - 1);
                if (roll < blocks.size()) {
                    this.tickBlock(chunk, index, section, blocks.getRaw(roll), this.random);
                }
            }
        }
    }

    void tickBlock(final LevelChunk chunk, final int sectionIndex, final LevelChunkSection section, final short position, final RandomSource random) {
        this.successes++;
        final BlockState state = section.states.get(position & 0xFFFF);
        if (!isReadOnlyUntilEvent(state.getBlock().getClass())) {
            ChunkPreview.pauseReaders();
        }
        this.tickState(chunk, sectionIndex, state, position, random);
    }

    void countSuccess() {
        this.successes++;
    }

    /** From Moonrise (GPL-3.0), ServerLevel.optimiseRandomTick. */
    private void tickState(final LevelChunk chunk, final int sectionIndex, final BlockState state, final short position, final RandomSource random) {
        // do not use a mutable pos, as some random tick implementations store the input without calling immutable()!
        final BlockPos pos = position(chunk, sectionIndex, position & 0xFFFF);
        state.randomTick(this.level, pos, random);
        if (!PlatformHooks.get().configFixMC224294()) {
            final FluidState fluid = state.getFluidState();
            if (fluid.isRandomlyTicking()) {
                fluid.randomTick(this.level, pos, random);
            }
        }
    }

    // ---- ticks with a seed of their own

    /** The same with another random source. */
    void freeze(final LevelChunk chunk, final RandomSource random) {
        this.successes++;
        this.level.tickPrecipitation(randomColumn(chunk, random));
    }

    /** True proves that {@link #freeze(LevelChunk, RandomSource)} with a source in the same state would do nothing. */
    boolean freezesNothing(final LevelChunk chunk, final long seed, final RandomSource random) {
        random.setSeed(seed);
        return Precipitation.doesNothing(this.level, randomColumn(chunk, random));
    }

    private static BlockPos randomColumn(final LevelChunk chunk, final RandomSource random) {
        return new BlockPos(chunk.locX << 4 | random.nextInt(16), 0, chunk.locZ << 4 | random.nextInt(16));
    }

    /** The place of the block that ticks, or -1 if the section has none. The tick goes on with {@code random}. */
    int draw(final LevelChunkSection section, final long seed, final RandomSource random) {
        random.setSeed(seed);
        final int ticks = section.weft$ticks();
        return ticks == 0 ? -1 : section.weft$tick(random.nextInt(ticks)) & 0xFFFF;
    }

    /** So many chunks away the ticks that {@link #doesNothing} tries out look at blocks. */
    static final int REACH = 1;

    /**
     * Runs a tick inside of a parallel loop, where every write throws {@link WeftAbort}. True proves that the same tick would do nothing
     * on the main thread either, as long as no block in reach changes.
     */
    boolean doesNothing(final LevelChunk chunk, final int sectionIndex, final long seed, final RandomSource random) {
        final LevelChunkSection section = chunk.getSections()[sectionIndex];
        final int place = this.draw(section, seed, random);
        if (place == -1) {
            return false;
        }
        final BlockState state = section.states.get(place);
        final Class<?> type = state.getBlock().getClass();
        if (type == PointedDripstoneBlock.class) {
            return PointedDripstoneBlock.weft$doesNothing(state, this.level, position(chunk, sectionIndex, place), random); // it may write without an event
        }
        if (!isReadOnlyUntilEvent(type) || type == LiquidBlock.class && !(state.getFluidState().getType() instanceof LavaFluid)) {
            return false;
        }
        try {
            this.tickState(chunk, sectionIndex, state, (short)place, random);
            return true;
        } catch (final WeftAbort wantsToWrite) {
            return false;
        }
    }

    /** The same for the verify mode: whatever it is, the original code runs and must not try to write. A section of -1 stands for a try to freeze. */
    boolean triesNothing(final LevelChunk chunk, final int sectionIndex, final long seed, final RandomSource random) {
        try {
            if (sectionIndex == -1) {
                random.setSeed(seed);
                this.level.tickPrecipitation(randomColumn(chunk, random));
            } else {
                final LevelChunkSection section = chunk.getSections()[sectionIndex];
                final int place = this.draw(section, seed, random);
                this.tickState(chunk, sectionIndex, section.states.get(place), (short)place, random);
            }
            return true;
        } catch (final WeftAbort | IllegalStateException wantsToWrite) { // the second one is for a random number of the level
            return false;
        }
    }

    /**
     * The blocks whose random tick has been read: before it calls an event or writes a block it only reads blocks within 16 blocks, light, settings,
     * and the random source that it was given. Every other block ticks on the main thread. Most ticks belong to these.
     */
    private static boolean isReadOnlyUntilEvent(final Class<?> block) {
        return block == GrassBlock.class || block == LiquidBlock.class || block == SnowLayerBlock.class || block == IceBlock.class || block == VineBlock.class
            || block == BambooStalkBlock.class || block == KelpBlock.class || block == BuddingAmethystBlock.class || block == MyceliumBlock.class;
    }

    /** Asked again for every section, because a tick can create the first ticking block of a section above. */
    private boolean mayTick(final LevelChunk chunk, final int sectionIndex) {
        if (chunk.weft$randomTicksChanged) {
            chunk.weft$countRandomTicks();
        }
        // a world with more than 64 sections has all bits set
        return (chunk.weft$randomTickSections >>> sectionIndex & 1L) != 0L;
    }

    private void refresh(final LevelChunk chunk) {
        // Sections report their changes. Only a plugin that replaces a section of a loaded chunk gets past that, and it is found within 64 ticks.
        if (chunk.weft$randomTicksChanged || ((chunk.locX + chunk.locZ * 31 + (int)this.level.getGameTime()) & 63) == 0) {
            chunk.weft$countRandomTicks();
        } else if (Weft.VERIFY) {
            final double known = chunk.weft$randomTickHazard;
            final long knownSections = chunk.weft$randomTickSections;
            chunk.weft$countRandomTicks();
            Verify.check("random_tick_count", known == chunk.weft$randomTickHazard && knownSections == chunk.weft$randomTickSections, () -> "missed a change in " + chunk.getPos());
        }
    }

    /** Over many chunks the number of successes has to match the chances of the dice. HazardTest is the real test, this one finds wrong inputs. */
    void verifyRate(final LevelChunk chunk, final int speed, final double ice) {
        double chance = -Math.expm1(-ice);
        for (final LevelChunkSection section : chunk.getSections()) {
            if (section.isRandomlyTickingBlocks()) {
                chance += section.weft$ticks() / (double)LevelChunkSection.SECTION_SIZE;
            }
        }
        this.expected += chance * Math.max(speed, 0);
        if (++this.chunks == 1_000_000) {
            final double expected = this.expected;
            final long successes = this.successes;
            Verify.check("random_tick_rate", Math.abs(successes - expected) < 5.0 * Math.sqrt(expected), () -> successes + " instead of " + expected);
            this.expected = 0.0;
            this.successes = 0L;
            this.chunks = 0;
        }
    }
}
