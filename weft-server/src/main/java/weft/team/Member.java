package weft.team;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import weft.area.Here;

/** What a thread of a {@link Team} has for itself. The others only look at the volatile fields, and at its part of the plan when that is finished. */
public final class Member {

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

    // ---- the turn
    int place;
    Kind kind;
    int turnState;
    boolean hasRight;
    /** It had the right when it came to a call. */
    boolean hadRight;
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
    int ownResource;
    int finished;

    // ---- counted since the last report
    long planNanos;
    long runNanos;
    long idleNanos;
    long waitNanos;
    long ran;
    long usesMade;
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
    }

    void reset() {
        this.uses = this.follows = this.finished = 0;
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
