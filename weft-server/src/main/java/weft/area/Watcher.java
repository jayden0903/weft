package weft.area;

import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

/**
 * Hears what turns are about to do inside of their own area. An area that one thread ticks in the order of its lists needs none ({@link Area#watch} is
 * null). The {@link Counter} is one; the team of an area (package C) becomes one: "was this in the plan?", the write right, and its check mode.
 *
 * <p>Called by the thread that runs the turn, before it does what it says, with {@code here.turn} set. Also between two turns, and for
 * scheduled ticks, spawning and the tracker: then {@code here.turn.entity} is null.</p>
 */
public interface Watcher {

    /**
     * Something is written that is not only the turn's own.
     *
     * @param pos where, or null if the gate does not know it
     */
    void outside(Here here, Cause cause, @Nullable BlockPos pos);

    /** An entity of this area is written, which can be the one whose turn it is. {@code cause} says what of it. */
    void writes(Here here, Entity entity, Cause cause);

    /** An entity gets into the lists of the level or out of them. */
    void changesLists(Here here, Entity entity);

    /** An entity is looked at that was not found by a search just now. */
    void looksAt(Here here, Entity entity);

    /**
     * Entities are searched.
     *
     * @param type a class, an {@code EntityType} or {@link Gate#OBSTACLES}
     */
    void searches(Here here, Object type, AABB box);

    /** Instead of a search something else said that nobody is in this box. Whoever gets there before the turn is over would be missed. */
    void asked(Here here, AABB box);

    /** Points of interest or distances to villages are read. */
    void looksAtPoints(Here here);
}
