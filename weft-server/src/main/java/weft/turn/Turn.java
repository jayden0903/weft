package weft.turn;

import ca.spottedleaf.moonrise.common.util.ThreadUnsafeRandom;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Entity;
import weft.area.Here;

/**
 * The smallest piece of a tick between two of which an area can rest: an entity with its riders (package C adds groups of containers and the second half of a
 * player). Holds what the turn has begun and a listener has to find again. During a lane turn the main thread has the object of
 * the caller, see {@link Here}.
 *
 * <p>Each thread reuses one object.</p>
 */
public final class Turn {

    /** Whose turn it is: the vehicle, not the rider. Null between turns, and for work that is nobody's turn, as scheduled ticks. */
    @Nullable
    public Entity entity;

    /** The member of a team that runs it, or null if no team does. Belongs to the thread like this object. */
    @Nullable
    public weft.team.Member member;

    /** Where what is sent in this turn waits until all are over, or null if it goes out at once. Belongs to the thread like this object. */
    @Nullable
    public weft.net.TapeStrip strip;

    /** Its own random numbers, which depend only on the tick and the id of the entity. Only used if {@link #ownRandom}. */
    public final ThreadUnsafeRandom random = new ThreadUnsafeRandom(0L);

    /** Whether {@link TurnRandom} and {@link Turns} hand out {@link #random}. Else Paper's shared numbers. */
    public boolean ownRandom;

    /** What the turn sends to several players at once. Null: {@link weft.net.Tape#MAIN}. A listener goes on with the same one, so everybody gets everything in the right order. */
    @Nullable
    public weft.net.Tape tape;

    /** Whose packet it handles. A listener goes on with it: what this player gets now is an answer. Null for everything else. */
    @Nullable
    public net.minecraft.network.PacketListener sender;

    /** The turn of an entity begins, with the numbers of the level. */
    public void begin(final Entity entity) {
        this.entity = entity;
    }

    /** The turn of an entity begins, with random numbers of its own. */
    public void begin(final Entity entity, final long tickSeed) {
        this.entity = entity;
        this.seed(tickSeed, entity.getId());
        this.ownRandom = true;
    }

    /**
     * Work of an area that is nobody's turn, as scheduled ticks and spawning, with random numbers of its own: several areas must not share the generator of the level.
     *
     * @param step another number for each step of the tick
     */
    public void beginWork(final long tickSeed, final int step) {
        this.entity = null;
        this.seed(tickSeed, Integer.MIN_VALUE + step); // ids of entities grow from 1
        this.ownRandom = true;
    }

    public void end() {
        this.entity = null;
        this.ownRandom = false;
    }

    void seed(final long tickSeed, final int entityId) {
        this.random.setSeed(mix(tickSeed + entityId * 0x9E3779B97F4A7C15L));
    }

    /** Neighbouring ids must not give similar numbers: a linear generator hardly changes its first output with the seed. MurmurHash3's finalizer in the variant of David Stafford (public domain). */
    static long mix(long z) {
        z = (z ^ (z >>> 30)) * 0xBF58476D1CE4E5B9L;
        z = (z ^ (z >>> 27)) * 0x94D049BB133111EBL;
        return z ^ (z >>> 31);
    }

    /** What the turn of the calling thread draws from, or null if that is the shared generator. */
    @Nullable
    public static ThreadUnsafeRandom currentRandom() {
        final Here here = Here.orNull();
        return here != null && here.turn.ownRandom ? here.turn.random : null;
    }

    @Override
    public String toString() {
        return this.entity == null ? "no turn" : "turn of " + this.entity;
    }
}
