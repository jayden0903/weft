package weft.worldgen;

import java.util.List;
import net.minecraft.core.BlockPos;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.levelgen.feature.ConfiguredFeature;
import net.minecraft.world.level.levelgen.placement.PlacedFeature;
import net.minecraft.world.level.levelgen.placement.PlacementContext;
import net.minecraft.world.level.levelgen.placement.PlacementModifier;
import weft.Switch;

/**
 * The places of a feature, found without streams. Paper chains one {@code flatMap} per rule, which finds the first place, puts the feature there, finds the second place, and
 * so on. Rules and features draw from the same random numbers, so that order is part of the world. Here every rule calls the next one directly, in the same order.
 *
 * <p>A rule that is not the server's own is asked for its stream, see {@link PlacementModifier#weft$positions}.</p>
 */
public final class Positions {

    public static final Switch SWITCH = Switch.of("gen.positions", true);

    public final PlacementContext context;
    public final RandomSource random;
    private final List<PlacementModifier> rules;
    private final int count;
    private final ConfiguredFeature<?, ?> feature;
    private final Decoration.Area area; // where every biome has the feature, null if this is not known
    private boolean placed;

    private Positions(final PlacedFeature feature, final PlacementContext context, final RandomSource random, final Decoration.Area area) {
        this.context = context;
        this.random = random;
        this.rules = feature.placement();
        this.count = this.rules.size();
        this.feature = feature.feature().value();
        this.area = area;
    }

    /** @param area not null if every biome in it has the feature */
    public static boolean place(final PlacedFeature feature, final PlacementContext context, final RandomSource random, final BlockPos pos, final Decoration.Area area) {
        final Positions positions = new Positions(feature, context, random, area);
        positions.next(0, pos);
        return positions.placed;
    }

    /** Called by a rule for every place it finds. */
    public void next(final int rule, final BlockPos pos) {
        if (rule != this.count) {
            this.rules.get(rule).weft$positions(this, rule + 1, pos);
        } else if (this.feature.place(this.context.getLevel(), this.context.generator(), this.random, pos)) {
            this.placed = true;
        }
    }

    /** Whether the biome at this place has the feature, whichever of the biomes around it is. */
    public boolean biomeFits(final BlockPos pos) {
        return this.area != null && this.area.contains(pos.getX(), pos.getZ());
    }
}
