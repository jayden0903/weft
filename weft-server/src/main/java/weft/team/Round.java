package weft.team;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import java.util.function.Consumer;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import weft.area.Area;
import weft.area.Here;
import weft.entity.EntityAhead;
import weft.lane.PluginTurns;

/** The turns of one pass of a {@link Team}: whose they are, in which order, and what happens in them. */
abstract class Round {

    /** So many places, some of them empty. */
    abstract int size();

    /** Whoever is at this place now, or null. */
    @Nullable
    abstract Entity at(int place);

    abstract void turn(Entity entity) throws Throwable;

    /** Reads the memory of a few turns before the first of them begins. */
    void readAhead(final int from, final int to) {
    }

    /** All turns are over and nobody runs, but the plan is still there. Main thread. */
    void over(final Plan plan, final int threads, final long nanos) {
    }

    /** Whether two players that can touch the same thing are the only ones who have to keep their order. */
    boolean isOfPlayers() {
        return false;
    }

    /** What the main thread does first while the others begin with the turns that nobody holds back, or null. */
    @Nullable
    Runnable before() {
        return null;
    }

    /** Whether the turn at this place has to wait until {@link #before} is over. Any thread, while the plan is made. {@code boxes} are those of {@link PlayerPlan}. */
    boolean isHeld(final int place, final double[] boxes) {
        return false;
    }

    /** Whether the player at this place is about to call a plugin. */
    boolean isLoud(final int place) {
        return false;
    }

    /** What the random numbers of the turns in an area of a divided level come from: the same as if one thread runs them. */
    abstract long seed(Area area);

    /** The turns of the tick list. */
    static final class Entities extends Round {

        private final IteratorSafeOrderedReferenceSet<Entity> list;
        private final int size;
        private final boolean ownList;
        private final Consumer<Entity> turn;

        Entities(final Area area, final IteratorSafeOrderedReferenceSet<Entity> list) {
            this.ownList = area.ownsLists();
            this.turn = area.level::weft$turn;
            this.list = list;
            this.size = list.weft$end();
        }

        @Override
        int size() {
            return this.size;
        }

        @Override
        Entity at(final int place) {
            return this.list.rawGet(place);
        }

        @Override
        void turn(final Entity entity) {
            if (this.ownList) { // as in Turns.forEach
                if (entity.weft$lastTurn == MinecraftServer.currentTick) {
                    return;
                }
                entity.weft$lastTurn = MinecraftServer.currentTick;
            }
            PluginTurns.run(Here.now(), entity, this.turn);
        }

        @Override
        long seed(final Area area) {
            return area.entitySeed();
        }

        @Override
        void readAhead(final int from, final int to) {
            EntityAhead.readBatch(this.list, from, to);
        }
    }
}
