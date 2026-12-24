package weft.worldgen.compile;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.concurrent.atomic.AtomicReferenceArray;
import javax.annotation.Nullable;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.levelgen.PositionalRandomFactory;

/** What all threads that generate one world have in common. Its tables hold numbers that depend on the world and the position alone. */
public final class Shared {
    static final int STONE = 0;
    static final int AIR = 1;
    static final int WATER = 2;
    static final int LAVA = 3;
    static final int COPPER = 4; // ore, raw block, stone around it
    static final int IRON = 7;

    /** Values of one column of 4x4 blocks. */
    record Row(int x, int z, double[] values) {
    }

    private static final VarHandle LONGS = MethodHandles.arrayElementVarHandle(long[].class);

    final Grid grid;
    final Plan plan;
    final Proof.Limit[] limits;
    /** What is known to be open when the first stage is done. */
    final Proof.Says openFirst;
    final boolean aquifers;
    final boolean veins;
    final int seaLevel;
    /** Below this is lava whatever the settings say. */
    final int bottom;
    /** Below this the open world is lava. */
    final int lavaTop;
    final int fluid; // the state of the open world below sea level
    /** The blocks for the numbers that chunks are made of. */
    final BlockState[] states;
    final Random aquiferRandom;
    final Random oreRandom;
    final boolean pureGround;
    final boolean barrierBetween; // the barrier noise is interpolated
    /** The first stage leaves out values that are surely below 0. */
    final boolean guesses;
    /** Places of temperature, humidity, continents, erosion, weirdness, depth and its two halves in the rows, -1 for those that are not there. */
    @Nullable
    final int[] climate;
    int arrays;
    int masks;
    int tests;
    int rowSize;
    private MethodHandle constructor;
    private final long[] ground = new long[8192];
    private final AtomicReferenceArray<Filler> idle = new AtomicReferenceArray<>(32);

    /** A source of random numbers per position: seeds of the usual generator, or the generator itself. */
    public record Random(long lo, long hi, @Nullable PositionalRandomFactory other) {
    }

    /** The settings of a world besides its functions. */
    record Settings(boolean aquifers, boolean veins, int seaLevel, int fluid, BlockState[] states, Random aquiferRandom, Random oreRandom) {
    }

    Shared(final Program program, final Grid grid, final Settings settings) {
        this.grid = grid;
        this.aquifers = settings.aquifers;
        this.veins = settings.veins;
        this.seaLevel = settings.seaLevel;
        this.bottom = Math.min(-54, settings.seaLevel);
        this.fluid = settings.fluid;
        this.lavaTop = settings.fluid == LAVA ? Math.max(this.bottom, settings.seaLevel) : this.bottom;
        this.states = settings.states;
        this.aquiferRandom = settings.aquiferRandom;
        this.oreRandom = settings.oreRandom;
        this.plan = new Plan(program, grid, settings.veins);
        this.openFirst = this.plan.stages.isEmpty() ? this.plan.open
            : this.plan.proof.restrict(this.plan.open, java.util.Set.copyOf(this.plan.stages.getFirst().corners()), false);
        this.pureGround = Maker.pure(program.ground);
        this.barrierBetween = Program.below(java.util.List.of(program.barrier)).stream().anyMatch(node -> node.op == Node.Op.CORNER_VALUE);
        final Maker maker = new Maker(program, grid, this.plan);
        this.constructor = maker.make();
        this.limits = this.plan.proof.limits.toArray(new Proof.Limit[0]);
        this.arrays = maker.arrays;
        this.masks = maker.masks;
        this.tests = maker.tests;
        this.guesses = maker.guesses;
        this.climate = maker.climate;
        this.rowSize = maker.rowSize();
    }

    /** The memory of a thread for the work on a chunk. */
    Filler take() {
        for (int i = 0; i < this.idle.length(); ++i) {
            if (this.idle.get(i) != null) {
                final Filler filler = this.idle.getAndSet(i, null);
                if (filler != null) {
                    return filler;
                }
            }
        }
        try {
            return (Filler) this.constructor.invokeExact(this);
        } catch (final RuntimeException | Error problem) {
            throw problem;
        } catch (final Throwable problem) {
            throw new IllegalStateException(problem);
        }
    }

    void give(final Filler filler) {
        for (int i = 0; i < this.idle.length(); ++i) {
            if (this.idle.get(i) == null && this.idle.compareAndSet(i, null, filler)) {
                return;
            }
        }
    }

    /** The state of the open world, below its fluid level or above. */
    int global(final int y) {
        return y < this.bottom ? LAVA : y < this.seaLevel ? this.fluid : AIR;
    }

    /** The row of a column for somebody who has no filler. */
    double[] row(final int quartX, final int quartZ) {
        final Row known = this.columns().rows[Columns.slot(quartX, quartZ)];
        if (known != null && known.x == quartX && known.z == quartZ) {
            return known.values;
        }
        final Filler filler = this.take();
        final double[] values = this.row(quartX, quartZ, filler);
        this.give(filler);
        return values;
    }

    double[] row(final int quartX, final int quartZ, final Filler filler) {
        final Row[] rows = this.columns().rows;
        final int slot = Columns.slot(quartX, quartZ);
        final Row known = rows[slot]; // all of its fields are final, so another thread sees them complete
        if (known != null && known.x == quartX && known.z == quartZ) {
            return known.values;
        }
        final double[] values = new double[this.rowSize];
        filler.rows(quartX << 2, quartZ << 2, values);
        rows[slot] = new Row(quartX, quartZ, values);
        return values;
    }

    /**
     * The rows of the columns that were made last, for the steps after the biomes and for aquifers, and the values of the first stage at the corners between
     * chunks, for the chunk on the other side. As long as there is memory.
     */
    static final class Columns {
        private static final int SIZE = 128; // 32 chunks with cells of 4 blocks

        private record Column(int x, int z, double[] values) {
        }

        private final Row[] rows = new Row[SIZE * SIZE];
        private final Column[] all = new Column[SIZE * SIZE];

        static int slot(final int x, final int z) {
            return (x & SIZE - 1) * SIZE + (z & SIZE - 1);
        }

        /** Null if it is not there. Nobody may write to it. */
        @Nullable
        double[] get(final int x, final int z) {
            final Column column = this.all[slot(x, z)]; // final fields again
            return column != null && column.x == x && column.z == z ? column.values : null;
        }

        void put(final int x, final int z, final double[] values) {
            this.all[slot(x, z)] = new Column(x, z, values);
        }
    }

    private volatile java.lang.ref.SoftReference<Columns> columns = new java.lang.ref.SoftReference<>(null);

    /** Two threads may make one each at the first time; then one of them is forgotten. A chunk that is being made keeps the one it began with. */
    Columns columns() {
        Columns columns = this.columns.get();
        if (columns == null) {
            columns = new Columns();
            this.columns = new java.lang.ref.SoftReference<>(columns);
        }
        return columns;
    }

    private static long key(final int quartX, final int quartZ) {
        return (quartX & 0xFFFFFFL) << 40 | (quartZ & 0xFFFFFFL) << 16;
    }

    private static int slot(final int quartX, final int quartZ) {
        return (quartX & 127) << 6 | quartZ & 63;
    }

    /** The highest corner with ground, -1 for none, or -2 if it is not known. */
    int ground(final int quartX, final int quartZ) {
        final long known = (long) LONGS.getOpaque(this.ground, slot(quartX, quartZ));
        return (known & 0xFFFFL) != 0L && (known & -65536L) == key(quartX, quartZ) ? (int) (known & 0xFFFFL) - 2 : -2;
    }

    void ground(final int quartX, final int quartZ, final int corner) {
        LONGS.setOpaque(this.ground, slot(quartX, quartZ), key(quartX, quartZ) | corner + 2);
    }
}
