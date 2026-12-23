package weft.area;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

/**
 * Counts what the gates are asked: {@code -Dweft.areas.count=true}, shown by {@code /weft areas}. How often a turn writes others, how
 * often it searches. For an area that one thread ticks.
 */
final class Counter implements Watcher {

    private final long[] outside = new long[Cause.values().length];
    private final long[] own = new long[Cause.values().length];
    private final long[] others = new long[Cause.values().length];
    private long lists;
    private long looks;
    private long searches;
    private long wide;
    private long asked;
    private long points;

    @Override
    public void outside(final Here here, final Cause cause, @Nullable final BlockPos pos) {
        ++this.outside[cause.ordinal()];
    }

    @Override
    public void writes(final Here here, final Entity entity, final Cause cause) {
        ++(here.turn.entity == entity ? this.own : this.others)[cause.ordinal()];
    }

    @Override
    public void changesLists(final Here here, final Entity entity) {
        ++this.lists;
    }

    @Override
    public void looksAt(final Here here, final Entity entity) {
        ++this.looks;
    }

    @Override
    public void searches(final Here here, final Object type, final AABB box) {
        ++this.searches;
        if (box.getXsize() > 34.0) {
            ++this.wide;
        }
    }

    @Override
    public void asked(final Here here, final AABB box) {
        ++this.asked;
    }

    @Override
    public void looksAtPoints(final Here here) {
        ++this.points;
    }

    /** What was counted since the last call. */
    List<String> describe() {
        final List<String> lines = new ArrayList<>();
        lines.add(String.format(Locale.ROOT, "  searches %d (more than 16 blocks around: %d), answered without %d, looks at others %d, at points %d, lists %d",
            this.searches, this.wide, this.asked, this.looks, this.points, this.lists));
        lines.add("  written without knowing whom:" + line(this.outside));
        lines.add("  written, own entity:" + line(this.own));
        lines.add("  written, other entity:" + line(this.others));
        this.searches = this.wide = this.asked = this.looks = this.points = this.lists = 0L;
        return lines;
    }

    private static String line(final long[] counts) {
        final StringBuilder out = new StringBuilder();
        for (final Cause cause : Cause.values()) {
            if (counts[cause.ordinal()] != 0L) {
                out.append(' ').append(cause.name().toLowerCase(Locale.ROOT)).append(' ').append(counts[cause.ordinal()]);
            }
        }
        Arrays.fill(counts, 0L);
        return out.isEmpty() ? " nothing" : out.toString();
    }
}
