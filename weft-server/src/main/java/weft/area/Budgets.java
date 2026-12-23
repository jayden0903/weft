package weft.area;

import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import weft.team.Team;

/**
 * The part that an area has of what a level may do in a tick: so many explosives, and so many inactive entities that wake up. The limits are few and for the whole level,
 * so they are handed out at the front, most of it to those that had use for it in the last tick. The sum is the limit of the level, and who gets what does not depend on
 * which area is faster.
 */
public final class Budgets {

    public static final int TNT = 0;
    public static final int ANIMALS = 1;
    public static final int VILLAGERS = 2;
    public static final int FLYING = 3;
    public static final int MONSTERS = 4;
    private static final int KINDS = 5;

    private final int[] left = new int[KINDS];
    private final int[] asked = new int[KINDS]; // since the last front

    Budgets() {
    }

    /** Null in an undivided level: then the numbers of the level count. */
    @Nullable
    public static Budgets of(final Entity entity) {
        final Area area = entity.weft$area;
        return area != null && area.ownsLists() ? area.current().budgets : null;
    }

    /** Whoever runs the area, or each thread of its team. */
    public boolean take(final int kind) {
        if (Team.isRunning()) {
            synchronized (this) {
                return this.takeNow(kind);
            }
        }
        return this.takeNow(kind);
    }

    private boolean takeNow(final int kind) {
        ++this.asked[kind];
        if (this.left[kind] <= 0) {
            return false;
        }
        --this.left[kind];
        return true;
    }

    /** Main thread at the front, after Paper has counted up what the level may do. */
    static void give(final Level level, final List<Area> areas, final int tick) {
        give(areas, TNT, Math.max(0, level.spigotConfig.maxTntTicksPerTick), tick);
        give(areas, ANIMALS, level.wakeupInactiveRemainingAnimals, tick);
        give(areas, VILLAGERS, level.wakeupInactiveRemainingVillagers, tick);
        give(areas, FLYING, level.wakeupInactiveRemainingFlying, tick);
        give(areas, MONSTERS, level.wakeupInactiveRemainingMonsters, tick);
        for (final Area area : areas) {
            Arrays.fill(area.budgets.asked, 0);
        }
    }

    private static void give(final List<Area> areas, final int kind, final int all, final int tick) {
        long weights = 0L;
        for (final Area area : areas) {
            weights += weight(area.budgets, kind, all);
        }
        long before = 0L;
        int given = 0;
        for (int i = 0; i < areas.size(); ++i) {
            final Budgets budgets = areas.get((i + tick) % areas.size()).budgets; // another one is the first each time: the rest of the divisions goes around
            before += weight(budgets, kind, all);
            final int share = (int)(all * before / weights) - given;
            budgets.left[kind] = share;
            given += share;
        }
    }

    private static long weight(final Budgets budgets, final int kind, final int all) {
        return 1L + 64L * Math.min(budgets.asked[kind], all);
    }

    /** Main thread at the end: what is left of the wake-ups is there for the next ticks. */
    static void takeBack(final Level level, final List<Area> areas) {
        final int[] left = new int[KINDS];
        for (final Area area : areas) {
            for (int i = 0; i < KINDS; ++i) {
                left[i] += area.budgets.left[i];
            }
        }
        level.wakeupInactiveRemainingAnimals = left[ANIMALS];
        level.wakeupInactiveRemainingVillagers = left[VILLAGERS];
        level.wakeupInactiveRemainingFlying = left[FLYING];
        level.wakeupInactiveRemainingMonsters = left[MONSTERS];
    }
}
