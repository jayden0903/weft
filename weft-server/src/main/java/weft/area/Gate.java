package weft.area;

import ca.spottedleaf.moonrise.patches.chunk_system.level.entity.EntityLookup;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.AABB;
import weft.lane.Lane;
import weft.lane.Locks;

/**
 * The questions that the server code asks before it touches something that may not belong to the running turn: does it belong to the {@link Area} of this
 * thread? The list of all places is in {@code design/r5/gates.md}. A gate stands <b>before</b> the first write.
 *
 * <table>
 * <caption>What a gate does</caption>
 * <tr><td>nothing runs (between ticks, front, end), only the main thread runs areas, or {@code weft.areas} is off</td><td>nothing: one read, see
 * {@link Areas#isAsking}</td></tr>
 * <tr><td>the thread has no {@link Here}, or helps with a loop</td><td>nothing. Such a thread reads only, or is refused by the server's checks</td></tr>
 * <tr><td>own area</td><td>nothing, or tells its {@link Watcher}</td></tr>
 * <tr><td>another area, main thread</td><td>{@link Lane#reach}: goes on when that area is at rest</td></tr>
 * <tr><td>another area, area thread</td><td>an exception: the place has to use {@link Lane#foreign}</td></tr>
 * </table>
 *
 * <p>To look at the place and the box of a foreign entity is always allowed, they are immutable objects. So {@link #looksAt} and the searches do
 * nothing about foreign ones.</p>
 */
public final class Gate {

    /** What {@link #searches} calls a search for entities that others can not walk through. */
    public static final Object OBSTACLES = new Object();

    private Gate() {
    }

    // ---- writes

    /**
     * Before something is written that is not only the turn's own, by code that does not know where it is. {@link Cause#owner} says whose it is. It can not be compared with
     * an area: use one of the others wherever the entity, the chunk or the place is known.
     */
    public static void outside(final Cause cause) {
        if (Areas.isAsking()) {
            outsideNow(cause);
        }
    }

    /** Before a block, a block entity or anything else of this chunk is written. */
    public static void outside(final Cause cause, final LevelChunk chunk) {
        if (Areas.isAsking()) {
            outsideNow(cause, chunk);
        }
    }

    /** Before something at this place is written: block events, scheduled ticks. */
    public static void outside(final Cause cause, final Level level, final BlockPos pos) {
        if (Areas.isAsking()) {
            outsideNow(cause, level, pos);
        }
    }

    /** Before an entity is written that need not be the one whose turn it is. */
    public static void writes(final Entity entity, final Cause cause) {
        if (entity.weft$writer == Thread.currentThread() && !Areas.VERIFY) {
            return;
        }
        if (Areas.isAsking()) {
            writesNow(entity, cause);
        }
        if (weft.team.Cards.unsettled || entity.weft$cards != null) { // in this order: whoever sees that they are settled also sees the card
            weft.team.Cards.stale(entity);
        }
    }

    /**
     * Before something happens to an entity, the turn's own or another one, that others notice: damage, a rider, a teleport, its death. In an area the same as {@link #writes}. In
     * a team it can end the plan for this entity.
     */
    public static void changes(final Entity entity, final Cause cause) {
        writes(entity, cause);
    }

    /** Somebody asks for an attribute of an entity, and can change it then. */
    public static void givesAttribute(final Entity entity) {
        writes(entity, Cause.ATTRIBUTE);
    }

    /**
     * An entity is about to come into this chunk. If an area thread moves it, it stays a guest there until the tick is over, but the server thread puts it into the lists of the area
     * that has the chunk at once: also in a turn of its own, when something is so fast that it is in other land after one step.
     */
    public static void comesTo(final Level level, final ChunkPos chunk) {
        if (Areas.isAsking() && AreaRun.isBeside() && Here.onServerThread()) {
            Lane.reach(level, chunk.x, chunk.z);
        }
    }

    /** Before an entity gets into the lists of the level or out of them. */
    public static void changesLists(final Entity entity) {
        if (Areas.isAsking()) {
            changesListsNow(entity);
        }
    }

    // ---- reads. For the watcher of the area

    /** Before a turn looks at an entity that it has not found by a search just now. Always true, for the use in conditions. */
    public static boolean looksAt(final Entity entity) {
        if (Areas.isAsking()) {
            looksAtNow(entity);
        }
        return true;
    }

    /** The same for one that the level has found by its id, or null. */
    @Nullable
    public static Entity found(@Nullable final Entity entity) {
        if (entity != null) {
            looksAt(entity);
        }
        return entity;
    }

    /**
     * Before entities are searched in a box.
     *
     * @param type a class, an {@code EntityType} or {@link #OBSTACLES}
     */
    public static void searches(final EntityLookup lookup, final Object type, final AABB box) {
        if (Areas.isAsking()) {
            searchesNow(lookup, type, box);
        }
    }

    /** Something else than a search has said that nobody is in this box. */
    public static void asked(final AABB box) {
        if (Areas.isAsking()) {
            askedNow(box, 0.0, 0.0);
        }
    }

    /** The same for a box that is inflated by these distances. */
    public static void asked(final AABB box, final double range, final double high) {
        if (Areas.isAsking()) {
            askedNow(box, range, high);
        }
    }

    /** Before a turn reads points of interest or distances to villages. */
    public static void looksAtPoints() {
        if (Areas.isAsking()) {
            looksAtPointsNow();
        }
    }

    // ---- while areas run. Methods of their own, so that those above are small enough to disappear in their callers

    private static void outsideNow(final Cause cause) {
        if (Areas.VERIFY) Locks.atGate(cause);
        final Here here = Here.orNull();
        if (here != null && here.area != null && here.area.watch != null) {
            here.area.watch.outside(here, cause, null);
        }
    }

    private static void outsideNow(final Cause cause, final LevelChunk chunk) {
        if (Areas.VERIFY) Locks.atGate(cause);
        final Here here = Here.orNull();
        if (here == null || !here.isTicking()) {
            return;
        }
        final Area area = chunk.weft$area;
        if (area != here.area && isForeign(here, area)) {
            Lane.touches(here, area, cause);
        } else if (here.area != null && here.area.watch != null) {
            here.area.watch.outside(here, cause, chunk.getPos().getWorldPosition());
        }
    }

    private static void outsideNow(final Cause cause, final Level level, final BlockPos pos) {
        if (Areas.VERIFY) Locks.atGate(cause);
        final Here here = Here.orNull();
        if (here == null || !here.isTicking()) {
            return;
        }
        final Area own = here.area;
        if (own != null && own.contains(level, pos.getX() >> 4, pos.getZ() >> 4)) {
            if (own.watch != null) {
                own.watch.outside(here, cause, pos);
            }
        } else {
            Lane.touches(here, level, pos, cause);
        }
    }

    private static void writesNow(final Entity entity, final Cause cause) {
        if (Areas.VERIFY) Locks.atGate(cause);
        final Here here = Here.orNull();
        if (here == null || !here.isTicking()) {
            return;
        }
        final Area area = entity.weft$area;
        if (area != here.area && isForeign(here, area)) {
            Lane.touches(here, area, cause);
        } else if (here.area != null && here.area.watch != null) {
            here.area.watch.writes(here, entity, cause);
        }
    }

    private static void changesListsNow(final Entity entity) {
        if (Areas.VERIFY) Locks.atGate(Cause.ENTITY_LISTS);
        final Here here = Here.orNull();
        if (here == null || !here.isTicking()) {
            return;
        }
        final Area area = entity.weft$area;
        if (area != here.area && isForeign(here, area)) {
            Lane.touches(here, area, Cause.ENTITY_LISTS);
        } else if (here.area != null && here.area.watch != null) {
            here.area.watch.changesLists(here, entity);
        }
    }

    private static void looksAtNow(final Entity entity) {
        final Here here = Here.orNull();
        if (here != null && here.area != null && here.area.watch != null && entity.weft$area == here.area) {
            here.area.watch.looksAt(here, entity);
        }
    }

    private static void searchesNow(final EntityLookup lookup, final Object type, final AABB box) {
        final Here here = Here.orNull();
        if (here == null) {
            return;
        }
        final Area own = here.area;
        if (own != null && (own.team != null || own.contains(lookup.world, box))) { // while a team runs, all other areas are at rest
            if (own.watch != null) {
                own.watch.searches(here, type, box);
            }
        } else if (!here.ofAreaThread) {
            Lane.reach(lookup.world, box); // whoever is found may be asked for everything
        }
    }

    private static void askedNow(final AABB box, final double range, final double high) {
        final Here here = Here.orNull();
        if (here != null && here.area != null && here.area.watch != null) {
            here.area.watch.asked(here, range == 0.0 && high == 0.0 ? box : box.inflate(range, high, range));
        }
    }

    private static void looksAtPointsNow() {
        final Here here = Here.orNull();
        if (here != null && here.area != null && here.area.watch != null) {
            here.area.watch.looksAtPoints(here);
        }
    }

    /** The first compare has failed: null is nobody's, and an area that was joined has another object. */
    private static boolean isForeign(final Here here, @Nullable final Area area) {
        return area != null && (here.area == null || area.current() != here.area.current());
    }
}
