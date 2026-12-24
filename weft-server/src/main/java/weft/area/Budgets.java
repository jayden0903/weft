package weft.area;

import java.util.Arrays;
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
    static final int KINDS = 5;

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

    // ---- in the slate of the level: only the numbers of the areas, one after the other

    /** Whoever runs the area, at the beginning of its tick: its part. */
    void readFrom(final Slate slate, final int index) {
        for (int kind = 0; kind < KINDS; ++kind) {
            this.left[kind] = slate.left[index * KINDS + kind];
            this.asked[kind] = 0;
        }
    }

    /** At its end: what it had use for, and what is left. */
    void writeTo(final Slate slate, final int index) {
        for (int kind = 0; kind < KINDS; ++kind) {
            slate.left[index * KINDS + kind] = this.left[kind];
            slate.asked[index * KINDS + kind] = this.asked[kind];
        }
    }

    /** Main thread at the front, after Paper has counted up what the level may do. */
    static void give(final Level level, final Slate slate, final int tick) {
        give(slate, TNT, Math.max(0, level.spigotConfig.maxTntTicksPerTick), tick);
        give(slate, ANIMALS, level.wakeupInactiveRemainingAnimals, tick);
        give(slate, VILLAGERS, level.wakeupInactiveRemainingVillagers, tick);
        give(slate, FLYING, level.wakeupInactiveRemainingFlying, tick);
        give(slate, MONSTERS, level.wakeupInactiveRemainingMonsters, tick);
        Arrays.fill(slate.asked, 0, slate.count * KINDS, 0); // of those that will not run in this tick
    }

    static void give(final Slate slate, final int kind, final int all, final int tick) {
        final int end = slate.count * KINDS;
        long weights = 0L;
        for (int i = kind; i < end; i += KINDS) {
            weights += weight(slate.asked[i], all);
        }
        long before = 0L;
        int given = 0;
        int next = tick % slate.count * KINDS + kind; // another one is the first each time: the rest of the divisions goes around
        for (int i = 0; i < slate.count; ++i) {
            before += weight(slate.asked[next], all);
            final int share = (int)(all * before / weights) - given;
            slate.left[next] = share;
            given += share;
            next = next + KINDS < end ? next + KINDS : kind;
        }
    }

    private static long weight(final int asked, final int all) {
        return 1L + 64L * Math.min(asked, all);
    }

    /** Main thread at the end: what is left of the wake-ups is there for the next ticks. */
    static void takeBack(final Level level, final Slate slate) {
        level.wakeupInactiveRemainingAnimals = left(slate, ANIMALS);
        level.wakeupInactiveRemainingVillagers = left(slate, VILLAGERS);
        level.wakeupInactiveRemainingFlying = left(slate, FLYING);
        level.wakeupInactiveRemainingMonsters = left(slate, MONSTERS);
    }

    private static int left(final Slate slate, final int kind) {
        int left = 0;
        for (int i = kind; i < slate.count * KINDS; i += KINDS) {
            left += slate.left[i];
        }
        return left;
    }
}
