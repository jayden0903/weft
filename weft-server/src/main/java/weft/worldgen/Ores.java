package weft.worldgen;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.WorldGenRegion;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.ImposterProtoChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.levelgen.feature.configurations.OreConfiguration;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.BlockStateMatchTest;
import net.minecraft.world.level.levelgen.structure.templatesystem.TagMatchTest;

/**
 * The blocks of a vein of ore. A vein is up to 64 spheres that lie nearly on top of each other, and Paper tests every block around each of them, ten times more than there are.
 * Here a row of blocks along z is one word: a sphere covers one stretch of it, and only the blocks no sphere before has covered are looked at, in the order of the original,
 * because the decision to leave out an ore beside air draws a random number.
 *
 * <p>One object per vein, on one thread.</p>
 */
public final class Ores {

    private final WorldGenRegion region;
    private final RandomSource random;
    private final float discard;
    private final OreConfiguration.TargetBlockState[] targets;
    private final int lowest;
    private final int highest;
    // the section the last block was in
    private LevelChunkSection section;
    private PalettedContainer<BlockState> states;
    private int sectionX;
    private int sectionY;
    private int sectionZ;
    private boolean finished; // the chunk is loaded for the players already: the server thread can change it or lend it to the thread that saves it at any moment
    // what the ore thinks of the block it looked at last
    private int lastId = -1;
    private BlockState last;
    private int matches;
    private int target = -1; // the one whose id in the palette is known, for the last block
    private int targetId;
    private boolean placed;

    private Ores(final WorldGenRegion region, final RandomSource random, final OreConfiguration config) {
        this.region = region;
        this.random = random;
        this.discard = config.discardChanceOnAirExposure;
        this.targets = config.targetStates.toArray(new OreConfiguration.TargetBlockState[0]);
        this.lowest = region.getMinY();
        this.highest = region.getMaxY();
    }

    /** Whether the tests of the ore only look at the block and draw no random numbers. */
    public static boolean known(final OreConfiguration config) {
        final List<OreConfiguration.TargetBlockState> targets = config.targetStates;
        if (targets.size() > 31) {
            return false;
        }
        for (int i = 0; i < targets.size(); ++i) {
            final Class<?> test = targets.get(i).target.getClass();
            if (test != TagMatchTest.class && test != BlockMatchTest.class && test != BlockStateMatchTest.class) {
                return false;
            }
        }
        return true;
    }

    /**
     * Whether the spheres (x, y, z, radius; a negative radius is none) stay inside the box the original counts its blocks in. They always should; if not, it would take two
     * blocks for the same.
     */
    public static boolean fits(final double[] spheres, final int x, final int y, final int z, final int width, final int height) {
        if (width > 62) {
            return false;
        }
        for (int i = 0; i < spheres.length; i += 4) {
            final double radius = spheres[i + 3];
            if (!(radius < 0.0) && !(Mth.floor(spheres[i] + radius) < x + width && Mth.floor(spheres[i + 1] + radius) < y + height && Mth.floor(spheres[i + 2] + radius) < z + width
                && spheres[i] + radius >= x && spheres[i + 1] + radius >= y && spheres[i + 2] + radius >= z)) {
                return false;
            }
        }
        return true;
    }

    public static boolean fill(
        final WorldGenRegion region, final RandomSource random, final OreConfiguration config, final double[] spheres, final int x, final int y, final int z, final int width, final int height
    ) {
        final Ores ores = new Ores(region, random, config);
        ores.fill(spheres, x, y, z, width, height);
        return ores.placed;
    }

    private void fill(final double[] spheres, final int x, final int y, final int z, final int width, final int height) {
        final long[] seen = new long[width * height]; // per row: the blocks that were looked at
        final double[] far = new double[width + 2];
        final double[] up = new double[height + 2];
        for (int sphere = 0; sphere < spheres.length; sphere += 4) {
            final double radius = spheres[sphere + 3];
            if (radius < 0.0) {
                continue;
            }
            final double centreX = spheres[sphere];
            final double centreY = spheres[sphere + 1];
            final double centreZ = spheres[sphere + 2];
            final int minX = Math.max(Mth.floor(centreX - radius), x);
            final int minY = Math.max(Math.max(Mth.floor(centreY - radius), y), this.lowest);
            final int minZ = Math.max(Mth.floor(centreZ - radius), z) - z;
            final int maxX = Mth.floor(centreX + radius);
            final int maxY = Math.min(Mth.floor(centreY + radius), this.highest);
            final int maxZ = Mth.floor(centreZ + radius) - z;
            for (int bz = minZ; bz <= maxZ; ++bz) {
                final double d = (bz + z + 0.5 - centreZ) / radius;
                far[bz] = d * d;
            }
            for (int by = minY; by <= maxY; ++by) {
                final double d = (by + 0.5 - centreY) / radius;
                up[by - y] = d * d;
            }
            for (int bx = minX; bx <= maxX; ++bx) {
                final double dx = (bx + 0.5 - centreX) / radius;
                final double squareX = dx * dx;
                for (int by = minY; by <= maxY; ++by) {
                    final double near = squareX + up[by - y];
                    long inside = 0L;
                    for (int bz = minZ; bz <= maxZ; ++bz) {
                        inside |= Double.doubleToRawLongBits(near + far[bz] - 1.0) >>> 63 << bz; // the sign: whether the sum is less than one
                    }
                    final int row = (by - y) * width + bx - x;
                    inside &= ~seen[row];
                    if (inside != 0L) {
                        seen[row] |= inside;
                        this.row(bx, by, z, inside);
                    }
                }
            }
        }
    }

    private void row(final int x, final int y, final int z, final long blocks) {
        for (long left = blocks; left != 0L; left &= left - 1L) {
            final int bz = z + Long.numberOfTrailingZeros(left);
            if (this.section == null || this.sectionZ != bz >> 4 || this.sectionX != x >> 4 || this.sectionY != y >> 4) {
                if (!this.enter(x, y, bz)) {
                    continue;
                }
            }
            this.block(x, y, bz);
        }
    }

    /** False if the vein may not change the block. */
    private boolean enter(final int x, final int y, final int z) {
        this.section = null;
        if (!this.region.weft$canWrite(x >> 4, z >> 4) && !this.region.ensureCanWrite(new BlockPos(x, y, z))) {
            return false; // the next block asks again
        }
        final ChunkAccess chunk = this.region.getChunk(x >> 4, z >> 4);
        final LevelChunkSection section = chunk.getSection(chunk.getSectionIndex(y));
        this.states = section.states;
        this.finished = chunk instanceof ImposterProtoChunk;
        this.sectionX = x >> 4;
        this.sectionY = y >> 4;
        this.sectionZ = z >> 4;
        this.lastId = -1;
        if (this.region.weft$canWrite(x >> 4, z >> 4)) {
            this.section = section; // else every block has to be asked for
            return true;
        }
        this.section = section;
        this.block(x, y, z);
        this.section = null;
        return false;
    }

    private void block(final int x, final int y, final int z) {
        final int index = (y & 15) << 8 | (z & 15) << 4 | x & 15;
        final int id = this.states.data.storage().get(index);
        if (id != this.lastId) {
            this.lastId = id;
            this.target = -1;
            final BlockState state = this.states.data.palette().valueFor(id);
            if (state != this.last) {
                this.last = state;
                this.matches = 0;
                for (int i = 0; i < this.targets.length; ++i) {
                    if (this.targets[i].target.test(state, this.random)) { // draws nothing, see known
                        this.matches |= 1 << i;
                    }
                }
            }
        }
        for (int left = this.matches; left != 0; left &= left - 1) {
            if (this.discard <= 0.0F || !(this.discard >= 1.0F) && this.random.nextFloat() >= this.discard || !this.besideAir(x, y, z)) {
                this.place(Integer.numberOfTrailingZeros(left), index);
                return;
            }
        }
    }

    private void place(final int target, final int index) {
        this.placed = true;
        final BlockState state = this.targets[target].state;
        if (this.finished) {
            putFinished(this.section, index, state);
            this.lastId = -1;
            return;
        }
        if (this.target != target) {
            if (!this.section.weft$countsAlike(this.last, state)) {
                this.section.setBlockState(index & 15, index >> 8, index >> 4 & 15, state, false);
                this.lastId = -1; // there may be a new palette now
                return;
            }
            final PalettedContainer.Data<BlockState> before = this.states.data;
            this.targetId = this.states.weft$idFor(state); // may put another storage and palette in place
            if (this.states.data != before) {
                this.lastId = this.states.data.storage().get(index);
            }
            this.target = target;
        }
        this.states.weft$setId(index, this.targetId, state);
    }

    /** Ore in land that was there before: block by block with the lock, so each asks again whether the section is lent, and before its palette gets a new entry. */
    static void putFinished(final LevelChunkSection section, final int index, final BlockState state) {
        section.setBlockState(index & 15, index >> 8, index >> 4 & 15, state, true);
    }

    private boolean besideAir(final int x, final int y, final int z) {
        for (final Direction direction : DIRECTIONS) {
            if (this.isAir(x + direction.getStepX(), y + direction.getStepY(), z + direction.getStepZ())) {
                return true;
            }
        }
        return false;
    }

    private static final Direction[] DIRECTIONS = Direction.values();

    private boolean isAir(final int x, final int y, final int z) {
        if (y < this.lowest || y > this.highest) {
            return true;
        }
        LevelChunkSection section = this.section;
        if (x >> 4 != this.sectionX || y >> 4 != this.sectionY || z >> 4 != this.sectionZ) {
            final ChunkAccess chunk = this.region.getChunk(x >> 4, z >> 4);
            section = chunk.getSection(chunk.getSectionIndex(y));
        }
        return section.getBlockState(x & 15, y & 15, z & 15).isAir();
    }
}
