package weft.worldgen.compile;

import ca.spottedleaf.moonrise.patches.collisions.CollisionUtil;
import it.unimi.dsi.fastutil.shorts.ShortList;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.world.level.biome.Climate;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.levelgen.Aquifer;
import net.minecraft.world.level.levelgen.Beardifier;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.level.levelgen.NoiseGeneratorSettings;
import net.minecraft.world.level.levelgen.NoiseSettings;
import net.minecraft.world.level.levelgen.OreVeinifier;
import net.minecraft.world.level.levelgen.RandomState;
import net.minecraft.world.level.levelgen.WeftRouterReader;
import weft.Switch;
import weft.worldgen.ColumnValues;
import weft.worldgen.NoiseStep;

/** The noise step of any world with code generated from its noise router: the three dimensions of the game and what data packs make of them. */
public final class CompiledStep implements NoiseStep {

    public static final Switch SWITCH = Switch.of("gen.compile", true);

    private static final org.slf4j.Logger LOGGER = com.mojang.logging.LogUtils.getLogger();

    private final Shared shared;
    private volatile boolean failed;

    /** One line in the log, and from now on this world is generated the usual way. */
    private void failed(final String where, final Throwable problem) {
        if (!this.failed) {
            this.failed = true;
            LOGGER.error("[weft] The compiled noise router failed at {}, this world is generated the usual way from now on. Please report this", where, problem);
        }
    }

    private CompiledStep(final Shared shared) {
        this.shared = shared;
    }

    @Nullable
    public static NoiseStep make(final NoiseGeneratorSettings settings, final RandomState random) {
        if (!SWITCH.enabled()) {
            return null;
        }
        try {
            final long start = System.nanoTime();
            final Grid grid = Grid.of(settings.noiseSettings());
            final Shared.Settings more = settings(settings, random);
            final Shared shared = new Shared(WeftRouterReader.read(random.router(), settings), grid, more);
            LOGGER.info("[weft] Noise router compiled in {} ms", (System.nanoTime() - start) / 1_000_000L);
            return new CompiledStep(shared);
        } catch (final Unsupported reason) {
            LOGGER.info("[weft] Noise router is not compiled, chunks of this world are generated the usual way: {}", reason.getMessage());
        } catch (final RuntimeException | LinkageError | StackOverflowError problem) {
            // the code can also be too large for a class
            LOGGER.warn("[weft] Noise router could not be compiled, chunks of this world are generated the usual way: {}", problem.toString());
            Dump.trace(problem);
        }
        return null;
    }

    private static Shared.Settings settings(final NoiseGeneratorSettings settings, final RandomState random) {
        final BlockState fluid = settings.defaultFluid();
        final int number;
        if (fluid == Blocks.WATER.defaultBlockState()) {
            number = Shared.WATER;
        } else if (fluid == Blocks.LAVA.defaultBlockState()) {
            number = Shared.LAVA;
        } else if (fluid == Blocks.AIR.defaultBlockState()) {
            number = Shared.AIR;
        } else {
            throw new Unsupported("default_fluid " + fluid);
        }
        final BlockState[] states = {
            settings.defaultBlock(), Blocks.AIR.defaultBlockState(), Blocks.WATER.defaultBlockState(), Blocks.LAVA.defaultBlockState(),
            null, null, null, null, null, null
        };
        System.arraycopy(OreVeinifier.weft$states(true), 0, states, Shared.COPPER, 3);
        System.arraycopy(OreVeinifier.weft$states(false), 0, states, Shared.IRON, 3);
        for (int i = 0; i < states.length; ++i) {
            if (!usable(states[i], i)) {
                throw new Unsupported("block " + states[i]);
            }
            for (int j = 0; j < i; ++j) {
                if (states[i] == states[j] && (j != 0 || i < Shared.COPPER || settings.oreVeinsEnabled())) {
                    throw new Unsupported("default_block " + states[i]);
                }
            }
        }
        return new Shared.Settings(
            settings.isAquifersEnabled(), settings.oreVeinsEnabled(), settings.seaLevel(), number, states,
            WeftRouterReader.random(random.aquiferRandom()), WeftRouterReader.random(random.oreRandom())
        );
    }

    /** What the counts and heightmaps below take for granted about the blocks. */
    private static boolean usable(final BlockState state, final int number) {
        final boolean fluid = number == Shared.WATER || number == Shared.LAVA;
        final boolean ticks = number == Shared.LAVA;
        final boolean air = number == Shared.AIR;
        return state.isAir() == air && !CollisionUtil.isSpecialCollidingBlock(state) && state.isRandomlyTicking() == ticks
            && state.getFluidState().isRandomlyTicking() == ticks && state.getFluidState().isEmpty() != fluid
            && Heightmap.Types.WORLD_SURFACE_WG.isOpaque().test(state) != air
            && Heightmap.Types.OCEAN_FLOOR_WG.isOpaque().test(state) == (!air && !fluid);
    }

    @Override
    public boolean on() {
        return !this.failed && SWITCH.on();
    }

    /** The nether and the end are higher than their noise. */
    @Override
    public boolean fits(final ChunkAccess chunk, final NoiseSettings noise) {
        return chunk.getMinY() <= noise.minY() && chunk.getMinY() + chunk.getHeight() >= noise.minY() + noise.height();
    }

    @Override
    public boolean plainClimate() {
        return this.shared.climate != null;
    }

    @Override
    public Climate.Sampler climate(final ChunkAccess chunk, final Climate.Sampler sampler) {
        final int x = chunk.getPos().x << 2;
        final int z = chunk.getPos().z << 2;
        final DensityFunction depth = this.columns(5, sampler.depth(), x, z);
        final DensityFunction[] halves = WeftRouterReader.halves(depth);
        return new Climate.Sampler(
            this.columns(0, sampler.temperature(), x, z), this.columns(1, sampler.humidity(), x, z), this.columns(2, sampler.continentalness(), x, z),
            this.columns(3, sampler.erosion(), x, z),
            halves == null ? depth : DensityFunctions.add(this.columns(6, halves[0], x, z), this.columns(7, halves[1], x, z)),
            this.columns(4, sampler.weirdness(), x, z), sampler.spawnTarget()
        );
    }

    @Override
    public int baseHeight(final int x, final int z, final Predicate<BlockState> stop) {
        final BlockState[] states = this.shared.states;
        int mask = 0;
        for (int i = 0; i < states.length; ++i) {
            mask |= stop.test(states[i]) ? 1 << i : 0;
        }
        final int solid = (1 << states.length) - 1 & ~(1 << Shared.AIR | 1 << Shared.WATER | 1 << Shared.LAVA);
        if ((mask & 1 << Shared.AIR) != 0 || (mask & solid) != solid) {
            return UNKNOWN;
        }
        try {
            final Filler filler = this.shared.take();
            final int height = filler.height(x, z, mask);
            this.shared.give(filler);
            return height;
        } catch (final RuntimeException | LinkageError problem) {
            this.failed("block " + x + " " + z, problem);
            return UNKNOWN;
        }
    }

    private DensityFunction columns(final int number, final DensityFunction original, final int quartX, final int quartZ) {
        final int place = this.shared.climate[number];
        return place < 0 ? original : new Columns(this, place, original, quartX, quartZ);
    }

    /** The columns of a chunk, from the rows that the noise step uses too. */
    private static final class Columns extends ColumnValues {
        private final CompiledStep step;
        private final DensityFunction original;
        private final int place;
        private final int x;
        private final int z;

        Columns(final CompiledStep step, final int place, final DensityFunction original, final int quartX, final int quartZ) {
            super(original, null, quartX, quartZ);
            this.step = step;
            this.original = original;
            this.place = place;
            this.x = quartX;
            this.z = quartZ;
        }

        @Override
        protected double value(final int column) {
            final int quartX = this.x + (column >> 2);
            final int quartZ = this.z + (column & 3);
            try {
                return this.step.shared.row(quartX, quartZ)[this.place];
            } catch (final RuntimeException | LinkageError problem) {
                this.step.failed("column " + quartX * 4 + " " + quartZ * 4, problem);
                return this.original.compute(new DensityFunction.SinglePointContext(quartX * 4, 0, quartZ * 4));
            }
        }
    }

    @Nullable
    @Override
    public InChunk fill(final ChunkAccess chunk, final Beardifier beard) {
        final int chunkX = chunk.getPos().x;
        final int chunkZ = chunk.getPos().z;
        final Filler filler;
        try {
            filler = this.shared.take();
            filler.chunk(chunkX, chunkZ, beard);
        } catch (final RuntimeException | LinkageError problem) {
            // the chunk is still as it was; the filler is not used again
            this.failed("chunk " + chunkX + " " + chunkZ, problem);
            return null;
        }
        this.write(chunk, filler);
        final InChunk result = new Chunk(this.shared, chunkX, chunkZ, filler.save(), filler.lastFlow());
        this.shared.give(filler);
        return result;
    }

    @Override
    public InChunk inChunk(final ChunkAccess chunk) {
        return new Chunk(this.shared, chunk.getPos().x, chunk.getPos().z, null, false);
    }

    private void write(final ChunkAccess chunk, final Filler filler) {
        final LevelChunkSection[] sections = chunk.getSections();
        final int below = this.shared.grid.minY() - chunk.getMinY(); // blocks of the world below the first one of the noise
        final int first = below >> 4;
        for (int i = 0; i < filler.orderCount.length; ++i) {
            if (filler.orderCount[i] != 0) {
                sections[first + i].weft$fill(
                    filler.out, i << 12, this.shared.states, Shared.AIR, filler.order[i], filler.orderCount[i], filler.air[i], this.shared.grid.cellWidth(), this.shared.grid.cellHeight()
                );
            }
        }
        for (int i = 0; i < filler.lavaCount; ++i) {
            sections[first + (filler.lava[i] >> 12)].weft$addTicking((short) (filler.lava[i] & 4095));
        }
        filler.heights(below);
        chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.OCEAN_FLOOR_WG).weft$raise(filler.floorHeights);
        chunk.getOrCreateHeightmapUnprimed(Heightmap.Types.WORLD_SURFACE_WG).weft$raise(filler.surfaceHeights);
        final ShortList[] marks = chunk.getPostProcessing();
        for (int i = 0; i < filler.markCount; ++i) {
            final int at = filler.marks[i];
            ChunkAccess.getOrCreateOffsetList(marks, first + (at >> 12)).add((short) (at & 15 | (at >> 8 & 15) << 4 | (at >> 4 & 15) << 8));
        }
    }

    /** What surface rules and carvers ask for. Used by one thread at a time. */
    private static final class Chunk implements InChunk, Aquifer {
        private final Shared shared;
        private final int chunkX;
        private final int chunkZ;
        @Nullable
        private final long[] saved;
        @Nullable
        private Filler filler; // from the first question until done()
        private final boolean lastFlow;
        private boolean flow;

        Chunk(final Shared shared, final int chunkX, final int chunkZ, @Nullable final long[] saved, final boolean lastFlow) {
            this.shared = shared;
            this.lastFlow = lastFlow;
            this.flow = lastFlow;
            this.chunkX = chunkX;
            this.chunkZ = chunkZ;
            this.saved = saved;
        }

        private Filler filler() {
            Filler filler = this.filler;
            if (filler == null) {
                filler = this.shared.take();
                filler.load(this.chunkX, this.chunkZ, this.saved);
                this.filler = filler;
            }
            return filler;
        }

        @Override
        public int preliminarySurfaceLevel(final int x, final int z) {
            if (this.shared.pureGround) {
                final int corner = this.shared.ground(x >> 2, z >> 2);
                if (corner != -2) {
                    return corner < 0 ? Filler.NONE : this.shared.grid.cornerHeight(corner);
                }
            }
            // the filler of a chunk is not kept until its carvers, which can be much later
            final Filler filler = this.shared.take();
            if (!this.shared.pureGround) {
                filler.load(this.chunkX, this.chunkZ, this.saved);
            }
            final int height = filler.surface(x, z);
            this.shared.give(filler);
            return height;
        }

        @Override
        public Aquifer aquifer() {
            return this;
        }

        @Nullable
        @Override
        public BlockState computeSubstance(final DensityFunction.FunctionContext context, final double substance) {
            this.flow = false;
            if (substance > 0.0) {
                return null;
            }
            final int y = context.blockY();
            if (!this.shared.aquifers) {
                return this.shared.states[this.shared.global(y)];
            }
            final Filler filler = this.filler();
            final int state = filler.substance(context.blockX(), y, context.blockZ(), substance);
            this.flow = filler.flow;
            return state == Shared.STONE ? null : this.shared.states[state];
        }

        @Override
        public boolean shouldScheduleFluidUpdate() {
            return this.flow;
        }

        @Override
        public void done() {
            final Filler filler = this.filler;
            this.flow = this.lastFlow;
            if (filler != null) {
                this.filler = null;
                this.shared.give(filler);
            }
        }
    }
}
