package weft.entity;

import io.papermc.paper.configuration.WorldConfiguration;
import io.papermc.paper.configuration.WorldConfiguration.Entities.Spawning.DespawnRangePair;
import java.util.Arrays;
import java.util.Map;
import net.minecraft.world.entity.MobCategory;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The configured despawn ranges of a level by category number. Paper looks into a hash map for every mob, every tick.
 *
 * <p>The array is dropped before every entity loop and when the configuration is loaded again.</p>
 */
public final class DespawnRanges {

    public static final Switch SWITCH = Switch.of("despawnranges", true);

    private static final int CATEGORIES = MobCategory.values().length;

    private DespawnRangePair[] pairs;
    private final double[] soft = new double[CATEGORIES];
    private final double[] hard = new double[CATEGORIES];
    /** {@link WorldGate#settings} when the limits were read. */
    private int settings;

    public void clear() {
        this.pairs = null;
        Arrays.fill(this.soft, Double.NaN);
        Arrays.fill(this.hard, Double.NaN);
    }

    /** Reads the limits for {@link PlayerReach}, before every entity loop. */
    public void load(final WorldConfiguration.Entities.Spawning configured) {
        for (final MobCategory category : MobCategory.values()) {
            final DespawnRangePair pair = configured.despawnRanges.get(category);
            final double soft = pair == null ? Double.NaN : pair.soft().weft$radius(configured.despawnRangeShape);
            final double hard = pair == null ? Double.NaN : pair.hard().weft$radius(configured.despawnRangeShape);
            final boolean usual = soft <= hard && hard < DistanceClock.RESET / 2.0;
            this.soft[category.ordinal()] = usual ? soft : Double.NaN;
            this.hard[category.ordinal()] = usual ? hard : Double.NaN;
        }
        this.settings = WorldGate.settings();
    }

    /** False after a listener has loaded the configuration again in the middle of the loop. Paper's way is used for the rest of it. */
    boolean isCurrent() {
        return this.settings == WorldGate.settings();
    }

    /** The soft limit, if it and the hard limit are the same in all directions. NaN otherwise, which makes every comparison false. */
    double soft(final int category) {
        return this.soft[category];
    }

    double hard(final int category) {
        return this.hard[category];
    }

    /** {@code configured.get(category)} */
    public DespawnRangePair get(final Map<MobCategory, DespawnRangePair> configured, final MobCategory category) {
        if (!SWITCH.on() || !this.isCurrent()) {
            return configured.get(category);
        }
        DespawnRangePair[] pairs = this.pairs;
        if (pairs == null) {
            pairs = this.pairs = new DespawnRangePair[CATEGORIES];
        }
        final int index = category.ordinal();
        DespawnRangePair pair = pairs[index];
        if (pair == null) {
            pair = pairs[index] = configured.get(category); // null stays null, as in Paper
        }
        if (Weft.VERIFY) {
            final DespawnRangePair found = pair;
            Verify.check("despawnranges", found == configured.get(category), () -> category + ": " + found);
        }
        return pair;
    }
}
