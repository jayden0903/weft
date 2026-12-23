package weft.team;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Entity;
import weft.entity.EntityAhead;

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

    /** Whether two players that can touch the same thing are the only ones who have to keep their order. */
    boolean isOfPlayers() {
        return false;
    }

    /** The turns of the tick list. */
    static final class Entities extends Round {

        private final IteratorSafeOrderedReferenceSet<Entity> list;
        private final int size;

        Entities(final IteratorSafeOrderedReferenceSet<Entity> list) {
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
            ((net.minecraft.server.level.ServerLevel)entity.level()).weft$turn(entity);
        }

        @Override
        void readAhead(final int from, final int to) {
            EntityAhead.readBatch(this.list, from, to);
        }
    }
}
