package weft.team;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import weft.area.Here;

/** What a thread of a {@link Team} has for itself. The others only look at the volatile fields, and at its part of the plan when that is finished. */
public final class Member extends Apart {

    // what it is doing, the same as Area.State
    static final int REST = 0;
    static final int RUN = 1;
    static final int CALL = 2;
    static final int WAIT = 3;

    final int slot;
    @Nullable
    Here here;

    volatile int state;
    /** Grows whenever one of its turns is over. */
    volatile int turns;
    /** Whose turn it runs, or null. */
    @Nullable
    volatile Entity entity;
    /** For whose end its turn waits. Under the lock of the team. */
    @Nullable
    Member waitsFor;
    /** What {@link #turns} of that one was then. If it is more now, the wait is over, whether this thread has noticed it or not. */
    int waitsTurn;

    // ---- the turn
    int place;
    Kind kind;
    int turnState;
    boolean hasRight;
    /** It had the right when it came to a call. */
    boolean hadRight;
    /** It stands because somebody else has the right. Written before {@link #state} says so, and after that is over. */
    boolean waitsRight;
    /** Listeners in its turn have looked at blocks, so it keeps the right until these are done, whatever they wait for. Main thread. */
    boolean looked;
    /** What it may write and look at without asking: its box with its reach and its way. */
    double nearMinX;
    double nearMinY;
    double nearMinZ;
    double nearMaxX;
    double nearMaxY;
    double nearMaxZ;
    AABB box;
    /** Entities that nobody else may write until the turn is over, and who had them before: somebody who stands until then, or null. */
    Entity[] held = new Entity[16];
    Member[] heldBefore = new Member[16];
    int heldCount;
    int born;
    int scheduled;
    int seenChanges;

    // ---- its part of the plan
    /** Turn and mode, next use of the same resource, resource. */
    int[] useTurn = new int[1024];
    int[] useNext = new int[1024];
    int[] useResource = new int[1024];
    int uses;
    int[] followTurn = new int[1024];
    int[] followNext = new int[1024];
    int follows;
    final Ints touched = new Ints();
    final Ints cells = new Ints();
    final Ints leaders = new Ints();
    int[] buffer = new int[256];
    final List<Entity> known = new ArrayList<>();
    int finished;
    /** Where its share goes on if it is not helping somebody: what comes there has been read ahead. */
    int expected = -1;

    // ---- counted since the last report
    final CoreCounts counts = new CoreCounts();
    long planNanos;
    long runNanos;
    /** Without a turn, also while the main thread has stopped everybody. */
    long idleNanos;
    long restNanos;
    /** Its thread has looked again at what listeners may have changed, see {@link Team}. */
    int heard;
    long waitNanos;
    long ran;
    long usesMade;
    /** Entities that the plan had to look at itself. */
    long asked;
    long edgesMade;
    long contacts;
    long swaps;
    long looks;
    long wide;
    /** Contacts with somebody who was made in the same pass by a turn that has no order with its own. */
    long newborns;
    long waits;
    long rights;
    long rightWaits;
    long calls;
    long again;
    long helped;
    final List<Learned> learned = new ArrayList<>();

    /** Somebody has looked farther than the plan knew. */
    record Learned(Kind kind, int state, @Nullable Object type, double range, double high) {
    }

    /** A growing list of numbers. */
    static final class Ints {
        int[] values = new int[256];
        int size;

        void add(final int value) {
            if (this.size == this.values.length) {
                this.values = Arrays.copyOf(this.values, this.size * 2);
            }
            this.values[this.size++] = value;
        }
    }

    Member(final int slot) {
        this.slot = slot;
        this.held = new Entity[64]; // so long that two members do not have theirs in one cache line
        this.heldBefore = new Member[64];
    }

    void reset() {
        this.uses = this.follows = this.finished = 0;
        this.expected = -1;
        this.touched.size = this.cells.size = this.leaders.size = 0;
    }

    void growUses() {
        this.useTurn = Arrays.copyOf(this.useTurn, this.uses * 2);
        this.useNext = Arrays.copyOf(this.useNext, this.uses * 2);
        this.useResource = Arrays.copyOf(this.useResource, this.uses * 2);
    }

    void growFollows() {
        this.followTurn = Arrays.copyOf(this.followTurn, this.follows * 2);
        this.followNext = Arrays.copyOf(this.followNext, this.follows * 2);
    }

    boolean isNear(final AABB box) {
        return box.minX >= this.nearMinX && box.maxX <= this.nearMaxX && box.minZ >= this.nearMinZ && box.maxZ <= this.nearMaxZ && box.minY >= this.nearMinY && box.maxY <= this.nearMaxY;
    }

    @Override
    public String toString() {
        return "member " + this.slot + " of the team, turn of " + this.entity;
    }
}
