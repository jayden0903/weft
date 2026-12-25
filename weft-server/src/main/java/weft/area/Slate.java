package weft.area;

import java.util.Arrays;
import java.util.List;
import net.minecraft.server.level.ServerLevel;

/**
 * What the main thread has to know of each area of a level at the front and at the end of a tick, side by side in a few arrays: with a hundred areas it is alone while it looks at
 * them, and each one lies somewhere else in memory, last written by another core. So whoever has run an area writes its line at the end, and the main thread goes over the arrays.
 *
 * <p>A line belongs to the runner of its area while areas run, and to the main thread otherwise.</p>
 */
final class Slate {

    int count;
    /** See {@link Budgets}: {@code KINDS} numbers for each area. */
    int[] asked = {};
    int[] left = {};
    /** So many ids of entities the area wants to be given, or 0. */
    int[] ids = {};
    int[] rows = {};
    long[] subTicks = {};
    /** What the next tick will cost, in nanoseconds, without a second half that comes later. */
    long[] costs = {};
    /** That second half. */
    long[] seconds = {};
    /** Connections that have ticked with their area and are still there. */
    int[] ticked = {};
    /** Whether plugins hear anything in it, or nobody knows, see {@link Loud}. */
    boolean[] loud = {};

    /** Main thread, when there are other areas or the same ones in another order. */
    void begin(final List<Area> areas) {
        this.count = areas.size();
        if (this.rows.length < this.count) {
            final int length = this.count + (this.count >> 1) + 8;
            this.asked = new int[length * Budgets.KINDS];
            this.left = new int[length * Budgets.KINDS];
            this.ids = new int[length];
            this.rows = new int[length];
            this.subTicks = new long[length];
            this.costs = new long[length];
            this.seconds = new long[length];
            this.ticked = new int[length];
            this.loud = new boolean[length];
        }
        for (int i = 0; i < this.count; ++i) {
            areas.get(i).index = i;
            this.write(areas.get(i));
        }
    }

    /** Whoever runs the area, when its tick is over, or when it has done something else. */
    void write(final Area area) {
        final int index = area.index;
        if (index < 0) {
            return; // its land has just come, begin() does it
        }
        area.budgets.writeTo(this, index);
        this.ids[index] = area.wantedEntityIds();
        this.rows[index] = area.table() == null ? 0 : area.table().size();
        this.subTicks[index] = area.subTicks;
        this.costs[index] = area.forecast();
        this.seconds[index] = area.tookSecond;
        this.ticked[index] = area.ticked;
        this.loud[index] = area.loud.isAny() || Allot.isRiddle(area);
    }

    /** Main thread at the front: the number of chunks that tick in all areas. */
    int allRows() {
        int sum = 0;
        for (int i = 0; i < this.count; ++i) {
            sum += this.rows[i];
        }
        return sum;
    }

    long allCosts() {
        long sum = 0L;
        for (int i = 0; i < this.count; ++i) {
            sum += this.costs[i] + this.seconds[i];
        }
        return sum;
    }

    static boolean isAnyLoud(final List<ServerLevel> levels) {
        for (int i = 0; i < levels.size(); ++i) {
            final Slate slate = levels.get(i).weft$areas.slate;
            for (int k = 0; k < slate.count; ++k) {
                if (slate.loud[k]) {
                    return true;
                }
            }
        }
        return false;
    }

    long lastSubTick() {
        long most = Long.MIN_VALUE;
        for (int i = 0; i < this.count; ++i) {
            most = Math.max(most, this.subTicks[i]);
        }
        return most;
    }

    /** How many connections have ticked with their areas. */
    int allTicked() {
        int sum = 0;
        for (int i = 0; i < this.count; ++i) {
            sum += this.ticked[i];
        }
        return sum;
    }

    /** An area that does not run in this tick must not leave the number of an earlier one there. */
    void forgetTicked() {
        Arrays.fill(this.ticked, 0, this.count, 0);
    }
}
