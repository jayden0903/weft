package weft.team;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import weft.area.Here;
import weft.turn.Turn;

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
    /** The main thread has stopped it for so long that it has given up its core. */
    volatile boolean sleeps;
    /** Grows whenever one of its turns is over. */
    volatile int turns;
    /**
     * The place of the turn that it runs, or -1. A number and not the entity: a member lives long, and each reference that is written into an old object costs a fence and a note for the garbage
     * collector. The turn itself has the entity, see {@link Turn#entity}.
     */
    volatile int running = -1;
    private static final VarHandle RUNNING;
    private static final VarHandle TURNS;

    static {
        try {
            RUNNING = MethodHandles.lookup().findVarHandle(Member.class, "running", int.class);
            TURNS = MethodHandles.lookup().findVarHandle(Member.class, "turns", int.class);
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * Its turn begins, by its own thread. Whoever reads it sees all that was written before, and that is enough: nobody is stopped by it, that is what the holder of the entity and {@link #state} are
     * for. A volatile write would wait until everything that this thread has written is in its cache, on x86 at every turn.
     */
    void runs(final int place) {
        RUNNING.setRelease(this, place);
    }

    /** The turn is over, see {@link #runs}. Before this thread waits for somebody it takes a lock, so nobody sees it wait before he sees this. */
    void over() {
        RUNNING.setRelease(this, -1);
        TURNS.setRelease(this, (int)TURNS.getOpaque(this) + 1);
    }

    /** Whose turn it runs, or null. For the thread that runs it, or does something for it. */
    @Nullable
    Entity entity() {
        return this.here.turn.entity;
    }

    /** For whose end its turn waits. Under the lock of the team. */
    @Nullable
    Member waitsFor;
    /** What {@link #turns} of that one was then. If it is more now, the wait is over, whether this thread has noticed it or not. */
    int waitsTurn;

    /** While the plan of the players is made: what is near the one it looks at, as soon as somebody has asked. */
    @Nullable
    java.util.List<Entity> near;
    /** The same step: the players whom that one can push. */
    final Ints touching = new Ints();

    // ---- the turn
    int place;
    int turnState;
    boolean hasRight;
    /** It had the right when it came to a call. */
    boolean hadRight;
    /** It stands because somebody else has the right. Written before {@link #state} says so, and after that is over. */
    boolean waitsRight;
    /** Listeners in its turn have looked at blocks, so it keeps the right until these are done, whatever they wait for. Main thread. */
    boolean looked;
    /** Verify mode: its turn began while the main thread had something else to do, see {@link Team}. */
    boolean beside;
    /** What it may write and look at without asking: its box with its reach and its way. */
    double nearMinX;
    double nearMinY;
    double nearMinZ;
    double nearMaxX;
    double nearMaxY;
    double nearMaxZ;
    /** Its box when the turn began. */
    double minX;
    double minY;
    double minZ;
    double maxX;
    double maxY;
    double maxZ;
    /** Whether it has only the entity whose turn it is, and nobody had that before. Else that one is in the list as well. */
    boolean holdsOwn;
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
    @Nullable
    final Record.Of record = Record.ON ? new Record.Of() : null;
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
        return "member " + this.slot + " of the team, turn at place " + this.running;
    }
}
