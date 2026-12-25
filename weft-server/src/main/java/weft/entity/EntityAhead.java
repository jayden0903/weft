package weft.entity;

import ca.spottedleaf.moonrise.common.list.IteratorSafeOrderedReferenceSet;
import java.util.function.Consumer;
import java.util.function.Supplier;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The loop over the entities of a level, which reads from every entity a little before its turn.
 *
 * <p>At 20 ticks per second the caches are cold when a tick starts, and an entity's turn follows one pointer after another
 * through dozens of small objects: the processor waits for the memory almost every time. Read for several entities in a
 * row without anything in between, the same objects are fetched at the same time. The values are not used.</p>
 */
public final class EntityAhead {

    public static final Switch SWITCH = Switch.of("ahead", true);

    /** What a mob at rest reads today: the blocks around it. The objects that it does not need any more are left out. */
    private static final Switch REST = Switch.of("aheadrest", true);

    private static final int BATCH = 8;

    /** Keeps the JIT from removing the reads. */
    public static int sink;

    private EntityAhead() {
    }

    /** As the iterator of the set: entities that are added during the loop are not visited, removed ones are left out. */
    public static void forEach(final IteratorSafeOrderedReferenceSet<Entity> entities, final Consumer<Entity> action) {
        forEach(entities, action, null);
    }

    /** @param onServerThread by an area thread that hands over what is left if its calls take too long, see {@link weft.lane.HandOver}: gives the action of the thread that it is called by */
    public static void forEach(final IteratorSafeOrderedReferenceSet<Entity> entities, final Consumer<Entity> action, @Nullable final Supplier<Consumer<Entity>> onServerThread) {
        final IteratorSafeOrderedReferenceSet.Iterator<Entity> expected = Weft.VERIFY ? entities.iterator() : null;
        entities.createRawIterator();
        try {
            forEach(entities, 0, entities.weft$listSize(), action, onServerThread, expected);
            if (Weft.VERIFY) {
                Verify.check("ahead", !expected.hasNext(), () -> "left out " + expected.next());
            }
        } finally {
            entities.finishRawIterator();
            if (Weft.VERIFY) {
                expected.finishedIterating();
            }
        }
    }

    private static void forEach(final IteratorSafeOrderedReferenceSet<Entity> entities, final int from, final int size, final Consumer<Entity> action,
                                @Nullable final Supplier<Consumer<Entity>> onServerThread, @Nullable final IteratorSafeOrderedReferenceSet.Iterator<Entity> expected) {
        final weft.area.Here here = onServerThread == null ? null : weft.area.Here.now();
        for (int i = from; i < size; ++i) {
            if (here != null && weft.lane.HandOver.isDue(here)) {
                final int next = i;
                weft.lane.HandOver.rest(here, () -> forEach(entities, next, size, onServerThread.get(), null, expected));
                return;
            }
            if (i % BATCH == 0 || i == from) {
                readAhead(entities, i, size);
            }
            final Entity entity = entities.rawGet(i);
            if (entity != null) {
                if (Weft.VERIFY) {
                    Verify.check("ahead", expected.hasNext() && expected.next() == entity, entity::toString);
                }
                action.accept(entity);
            }
        }
    }

    /** The same for a few entities whose turns come next. Any thread that is about to run them. */
    public static void readBatch(final IteratorSafeOrderedReferenceSet<Entity> entities, final int from, final int to) {
        if (!SWITCH.on()) {
            return;
        }
        final boolean rest = REST.on();
        int sum = 0;
        try {
            for (int i = from; i < to; ++i) {
                final Entity entity = entities.rawGet(i);
                sum += entity == null ? 0 : readLines(entity);
            }
            for (int i = from; i < to; ++i) {
                final Entity entity = entities.rawGet(i);
                sum += entity == null || !isLikelyActive(entity) ? 0 : rest ? readRestingParts(entity) : readParts(entity);
            }
            for (int i = from; i < to; ++i) {
                final Entity entity = entities.rawGet(i);
                sum += entity == null || !isLikelyActive(entity) ? 0 : readRest(entity, rest);
            }
        } catch (final RuntimeException ignored) {
            // see readAhead
        }
        if (sum == NEVER) {
            sink = sum;
        }
    }

    /**
     * The same for the share of one thread, which it takes in this order.
     *
     * @param next the first of the turns that come now
     * @param to the end of them
     * @param end the end of the share
     * @param goesOn whether the turns before these were run just now: then the next ones have been read half already
     */
    public static void readShare(final Entity[] entities, final int[] order, final int next, final int to, final int end, final boolean goesOn) {
        if (!SWITCH.on()) {
            return;
        }
        final boolean rest = REST.on();
        int sum = 0;
        try {
            for (int i = goesOn ? next + 2 * BATCH : next, last = Math.min(end, to + 2 * BATCH); i < last; ++i) {
                final Entity entity = entities[order[i]];
                sum += entity == null ? 0 : readLines(entity);
            }
            for (int i = goesOn ? next + BATCH : next, last = Math.min(end, to + BATCH); i < last; ++i) {
                final Entity entity = entities[order[i]];
                sum += entity == null || !isLikelyActive(entity) ? 0 : rest ? readRestingParts(entity) : readParts(entity);
            }
            for (int i = next; i < to; ++i) {
                final Entity entity = entities[order[i]];
                sum += entity == null || !isLikelyActive(entity) ? 0 : readRest(entity, rest);
            }
        } catch (final RuntimeException ignored) {
            // see readAhead
        }
        if (sum == NEVER) {
            sink = sum; // a line that all threads write would be dearer than what is read here
        }
    }

    private static final int NEVER = 0x5EED_1234;

    private static void readAhead(final IteratorSafeOrderedReferenceSet<Entity> entities, final int next, final int size) {
        try {
            sink = read(entities, next, size);
        } catch (final RuntimeException ignored) {
            // a plugin's mob can lack an object that vanilla mobs have: if it needs it, it fails in its own turn, as in Paper
        }
    }

    /** The entities of three batches at once: each step needs the memory that the step before has asked for. */
    private static int read(final IteratorSafeOrderedReferenceSet<Entity> entities, final int next, final int size) {
        final boolean rest = REST.on();
        int sum = 0;
        for (int i = next == 0 ? 0 : next + 2 * BATCH, end = Math.min(size, next + 3 * BATCH); i < end; ++i) {
            final Entity entity = entities.rawGet(i);
            if (entity != null) {
                sum += readLines(entity);
            }
        }
        for (int i = next == 0 ? 0 : next + BATCH, end = Math.min(size, next + 2 * BATCH); i < end; ++i) {
            final Entity entity = entities.rawGet(i);
            if (entity != null && isLikelyActive(entity)) {
                sum += rest ? readRestingParts(entity) : readParts(entity);
            } else if (entity != null) {
                sum += entity.weft$readBox(); // for the question whether it is active
            }
        }
        for (int i = next, end = Math.min(size, next + BATCH); i < end; ++i) {
            final Entity entity = entities.rawGet(i);
            if (entity != null && isLikelyActive(entity)) {
                sum += readRest(entity, rest);
            }
        }
        return sum;
    }

    private static int readRest(final Entity entity, final boolean rest) {
        int sum = rest ? Surroundings.readAhead(entity) : entity.weft$readData();
        if (entity instanceof final Mob mob) {
            sum += weft.ai.GoalDraws.SWITCH.on() && mob.weft$goalDraws != null ? mob.weft$goalDraws.readProgram()
                : mob.goalSelector.weft$readGoals() + mob.targetSelector.weft$readGoals();
        }
        return sum;
    }

    /** Whether it is in activation range is only known in its turn, see {@link Activation}. Most were in the last tick, too. */
    private static boolean isLikelyActive(final Entity entity) {
        return entity.activatedTick >= MinecraftServer.currentTick - 1;
    }

    private static int readLines(final Entity entity) {
        int sum = entity.weft$readLines();
        if (entity instanceof final LivingEntity living) {
            sum += living.weft$readLivingLines();
            if (entity instanceof final Mob mob) {
                sum += mob.weft$readMobLines();
            }
        }
        return sum;
    }

    private static int readParts(final Entity entity) {
        int sum = entity.weft$readParts();
        if (entity instanceof final LivingEntity living) {
            sum += living.weft$readLivingParts();
            if (entity instanceof final Mob mob) {
                sum += mob.weft$readMobParts();
            }
        }
        return sum;
    }

    private static int readRestingParts(final Entity entity) {
        int sum = entity.weft$readRestingParts();
        if (entity instanceof final LivingEntity living) {
            sum += living.weft$readRestingLivingParts();
            if (entity instanceof final Mob mob) {
                sum += mob.weft$readMobParts();
            }
        }
        return sum;
    }
}
