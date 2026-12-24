package weft.spawn;

import java.util.Arrays;
import javax.annotation.Nullable;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import weft.Switch;
import weft.Verify;

/**
 * Fish only spawn within 64 blocks of a player, but attempts start in all chunks within 128. Three of four start so far away that
 * hardly any walk gets close enough. This knows the exact chance that a walk gets that far. So one roll decides whether an attempt
 * takes place at all, before anything of its chunk is read. If it does, its moves are drawn until a pack gets that far. The
 * other attempts have no effect, wherever they walk.
 */
final class SpawnRange {

    static final Switch SWITCH = Switch.of("spawnrange", true);

    private static final int START_RANGE = 128; // attempts start in chunks that are at most so far away from a player
    /** Farther away nothing is won, and the moves would have to be drawn too often. */
    private static final double LEAST_CHANCE = 0.001;
    private static final double ROUNDING = 1.0E-3;
    /** The chances for longer walks, which only a data pack can have, would take a second to compute. For 8 steps it is a few milliseconds. */
    private static final int MOST_STEPS = 16;
    private static final int CHECKED = 20_000; // walks for one check

    /** The last one that was made, because all levels need the same. */
    @Nullable
    private static volatile SpawnRange last;

    private final int steps;
    private final double range;
    /** The chance that a walk is at least so many blocks away from its start at one of its steps, by the number of blocks. */
    private final double[] chances;

    // verify only
    private double expected;
    private int arrived;
    private int walks;

    /**
     * @param steps the longest walk
     * @param range nothing can spawn farther than that from the closest player
     * @return null if that does not help
     */
    @Nullable
    static SpawnRange of(final int steps, final double range) {
        if (steps > MOST_STEPS || range <= 0.0 || range >= START_RANGE) {
            return null;
        }
        SpawnRange known = last;
        if (known == null || known.steps != steps || known.range != range) {
            last = known = new SpawnRange(steps, range);
        }
        return known;
    }

    private SpawnRange(final int steps, final double range) {
        this.steps = steps;
        this.range = range;
        double[] chances = {1.0};
        for (double chance; (chance = walkChance(steps, chances.length)) >= LEAST_CHANCE; ) {
            chances = Arrays.copyOf(chances, chances.length + 1);
            chances[chances.length - 1] = chance;
        }
        this.chances = chances;
    }

    /** Follows all walks at once, until they leave the circle. */
    private static double walkChance(final int steps, final int radius) {
        final int width = 2 * radius + 1;
        double[][] inside = new double[width][width];
        inside[radius][radius] = 1.0;
        double left = 0.0;
        for (int step = 0; step < steps; ++step) {
            final double[][] moved = moved(moved(inside)); // in one direction, then in the other
            double before = 0.0;
            double after = 0.0;
            for (int x = 0; x < width; ++x) {
                for (int z = 0; z < width; ++z) {
                    before += inside[x][z];
                    if (isWithin(x - radius, z - radius, radius)) {
                        after += moved[x][z];
                    } else {
                        moved[x][z] = 0.0;
                    }
                }
            }
            left += before - after;
            inside = moved;
        }
        return left;
    }

    /** One draw of nextInt(6) - nextInt(6) is added to the second index, and then the indexes change places. */
    private static double[][] moved(final double[][] from) {
        final int width = from.length;
        final double[][] to = new double[width][width];
        for (int row = 0; row < width; ++row) {
            for (int i = 0; i < width; ++i) {
                double sum = 0.0;
                for (int j = Math.max(i - 5, 0); j <= Math.min(i + 5, width - 1); ++j) {
                    sum += from[row][j] * (6 - Math.abs(i - j));
                }
                to[i][row] = sum / 36.0;
            }
        }
        return to;
    }

    static boolean isWithin(final int x, final int z, final int radius) {
        return x * x + z * z < radius * radius;
    }

    /** The chance that at least one of the packs gets so far. */
    double chance(final int radius, final int packs) {
        double none = 1.0;
        for (int pack = 0; pack < packs; ++pack) {
            none *= 1.0 - this.chances[radius];
        }
        return 1.0 - none;
    }

    /** How far a walk from this distance to the closest player has to get before something can spawn. */
    int radius(final double distance) {
        return (int)Mth.clamp(distance - this.range - ROUNDING, 0.0, this.chances.length - 1);
    }

    /** Makes a walk and compares how many get to a random distance with the chances. */
    void verify(final RandomSource random) {
        final int radius = random.nextInt(this.chances.length);
        int x = 0;
        int z = 0;
        boolean arrives = radius == 0;
        for (int step = 0; step < this.steps; ++step) {
            x += random.nextInt(6) - random.nextInt(6);
            z += random.nextInt(6) - random.nextInt(6);
            arrives |= !isWithin(x, z, radius);
        }
        final double expected;
        final int arrived;
        synchronized (this) { // the areas and levels of several threads count together
            this.expected += this.chances[radius];
            this.arrived += arrives ? 1 : 0;
            if (++this.walks != CHECKED) {
                return;
            }
            expected = this.expected;
            arrived = this.arrived;
            this.expected = 0.0;
            this.arrived = 0;
            this.walks = 0;
        }
        Verify.check("spawnrange.chance", Math.abs(arrived - expected) < 5.0 * Math.sqrt(expected), () -> arrived + " walks instead of " + expected);
    }
}
