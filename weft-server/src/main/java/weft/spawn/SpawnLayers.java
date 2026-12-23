package weft.spawn;

import net.minecraft.world.entity.MobCategory;

/**
 * At which heights around a chunk the biomes have axolotls and fish. These two are the categories that hardly ever fill up, so
 * most attempts are for them, but only the lush caves have axolotls, and only the sea, the rivers and the lush caves have fish. A walk
 * stays at the height of its start, so an attempt that starts in another layer finds an empty list.
 *
 * <p>One bit per chunk section, from the bottom.</p>
 *
 * @param axolotls sections where some biome or structure has axolotls
 * @param fish     the same for {@link MobCategory#WATER_AMBIENT}
 * @param manyFish those of them where Paper does not roll for the fish first, see {@link SpawnWalk#NO_FISH}
 */
public record SpawnLayers(long axolotls, long fish, long manyFish) {

    /** Per {@link #indexOf}. */
    public static final int CATEGORIES = 2;

    static final SpawnLayers ALL = new SpawnLayers(-1L, -1L, -1L);
    private static final SpawnLayers NONE = new SpawnLayers(0L, 0L, 0L);

    static SpawnLayers of(final long axolotls, final long fish, final long manyFish) {
        return (axolotls | fish) == 0L ? NONE : new SpawnLayers(axolotls, fish, manyFish);
    }

    /** The number of a category that has layers, or -1. */
    public static int indexOf(final int category) {
        return category == MobCategory.AXOLOTLS.ordinal() ? 0 : category == MobCategory.WATER_AMBIENT.ordinal() ? 1 : -1;
    }

    /** The layers in which an attempt can start: the biome of a block may be the one 5 blocks above or below. */
    SpawnLayers reachable() {
        return this == NONE || this == ALL ? this : new SpawnLayers(spread(this.axolotls), spread(this.fish), spread(this.manyFish));
    }

    private static long spread(final long layers) {
        return layers | layers << 1 | layers >>> 1;
    }

    /** The chance of an attempt to get past its start, if {@code bySection} are the chances to start in each section and get past that. */
    public double chance(final int index, final double[] bySection) {
        return index == 0 ? sum(this.axolotls, bySection) : sum(this.manyFish, bySection) + sum(this.fish & ~this.manyFish, bySection) * SpawnWalk.ANY_FISH;
    }

    private static double sum(final long layers, final double[] bySection) {
        double sum = 0.0;
        for (int i = 0; i < bySection.length; ++i) {
            sum += has(layers, i) ? bySection[i] : 0.0;
        }
        return sum;
    }

    /** Levels with more than 63 sections have all bits. */
    static boolean has(final long layers, final int section) {
        return (layers >>> section & 1L) != 0L;
    }
}
