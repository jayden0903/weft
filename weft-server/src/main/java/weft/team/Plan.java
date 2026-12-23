package weft.team;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import weft.turn.Links;

/**
 * Which turns of a pass have to keep the order of the list. All members make it together before the first turn runs.
 *
 * <p>A turn <b>uses</b> things: itself, whoever it can push, hit or carry (writes), whoever it looks for or refers to (reads). Everything has a queue of those who use
 * it, in the order of the list: a writer waits for all before it, a reader for the last writer before it. So also two mobs keep their order that
 * can not touch each other but both push a third one between them.</p>
 *
 * <p>A place, the index in the list, stands for the entity there. An entity with a vehicle is the vehicle. A tile of 8 x 8 blocks with many entities is one thing: everybody
 * in it and next to it stands in one queue, instead of a queue for each of them.</p>
 *
 * <p>Three steps, and a step begins when the one before it is finished: {@link #enter} puts everybody into a table of tiles, {@link #use} finds what each turn uses,
 * {@link #link} makes numbers and lists out of it: how many a turn {@link #waits} for, and who follows it.</p>
 */
final class Plan {

    static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);
    private static final VarHandle LONGS = MethodHandles.arrayElementVarHandle(long[].class);

    /** So many entities in a tile make it one thing. */
    static final int DENSE = Integer.getInteger("weft.team.dense", 12);

    /** Whether a mob that only looks at others keeps its order with them. If not, it sees them as they are before or after their turns, never in the middle of one. */
    private static final boolean LOOKS = !"false".equals(System.getProperty("weft.team.looks"));

    static final int READ = 0;
    static final int WRITE = 1;

    private static final int INDEX_BITS = 25;
    private static final int INDEX_MASK = (1 << INDEX_BITS) - 1;
    /** A long range is asked a little farther: others move too. */
    private static final double MOVES = 1.0;
    /** In the second half of its turn a player picks up what is within one block. So far apart two of them have nothing in common. */
    private static final double PLAYERS_APART = 2.25;
    /** Half of the width of an entity: it is entered where its middle is. */
    private static final double HALF = 1.0;

    Member[] members = {};
    int size;
    /** Null where nobody is any more. */
    Entity[] entities = {};
    Kind[] kinds;
    byte[] states;
    private float[] x;
    private float[] z;
    /** What the entity at this place is in the queues: its place, that of its vehicle, or {@link #size} and more for a tile. */
    int[] resource;
    /** The uses of a turn lie side by side in the arrays of the member who found them. */
    private int[] firstUse;
    private int[] useCount;

    // the run
    int[] waits;
    int[] begun;
    int[] followers;

    // tiles
    private int cellMask;
    private int cellShift;
    private long[] cellKey = {};
    private int[] cellHead;
    private int[] cellCount;
    private int[] cellOf;
    private int[] nextInCell;
    /** For each thing the last use that was entered. */
    private int[] users;

    /** For each interest who is one. */
    private int[][] interested = {};
    private final int[] interestedCount = new int[Interests.MOST];
    private long present;
    private boolean ofPlayers;

    int[] fences = new int[16];
    int fenceCount;

    /** Main thread. Everything is as it has to be at the start of a pass: whatever a pass writes and the next one does not overwrite it cleans up itself. */
    void prepare(final int size, final int members, final boolean ofPlayers) {
        this.ofPlayers = ofPlayers;
        if (size > this.entities.length || this.cellKey.length < size * 2) {
            final int capacity = Math.max(1024, Mth.smallestEncompassingPowerOfTwo(size + (size >> 1)));
            this.entities = new Entity[capacity];
            this.kinds = new Kind[capacity];
            this.states = new byte[capacity];
            this.x = new float[capacity];
            this.z = new float[capacity];
            this.resource = new int[capacity];
            this.firstUse = new int[capacity];
            this.useCount = new int[capacity];
            this.waits = new int[capacity];
            this.begun = new int[capacity];
            this.followers = new int[capacity];
            this.cellOf = new int[capacity];
            this.nextInCell = new int[capacity];
            this.interested = new int[0][];
            this.makeTable(capacity);
        }
        this.size = size;
        if (this.interested.length < Interests.count()) {
            this.interested = new int[Interests.count()][this.entities.length];
        }
        Arrays.fill(this.interestedCount, 0);
        this.fenceCount = 0;
        if (this.members.length < members) {
            final Member[] more = Arrays.copyOf(this.members, members);
            for (int i = this.members.length; i < members; ++i) {
                more[i] = new Member(i);
            }
            this.members = more;
        }
        for (final Member member : this.members) {
            member.reset();
        }
    }

    private void makeTable(final int capacity) {
        final int cells = capacity * 2;
        this.cellMask = cells - 1;
        this.cellShift = 64 - Integer.numberOfTrailingZeros(cells);
        this.cellKey = new long[cells];
        this.cellHead = new int[cells];
        this.cellCount = new int[cells];
        this.users = new int[capacity + cells];
        Arrays.fill(this.cellHead, -1);
        Arrays.fill(this.users, -1);
    }

    /** After a failure in the middle of a pass. */
    void forget() {
        this.entities = new Entity[0];
        this.cellKey = new long[0];
    }

    /** Keeps nobody in memory for longer than a pass. */
    void release() {
        Arrays.fill(this.entities, 0, this.size, null);
    }

    // ---- first step

    void enter(final Round round, final int from, final int to, final Member member) {
        final int interests = Interests.count();
        for (int i = from; i < to; ++i) {
            final Entity entity = round.at(i);
            this.waits[i] = 0;
            this.followers[i] = -1;
            this.begun[i] = 0;
            this.useCount[i] = 0;
            this.resource[i] = i;
            this.cellOf[i] = -1;
            this.entities[i] = entity;
            if (entity == null) {
                continue;
            }
            entity.weft$turnPlace = i;
            final Kind kind = Kind.of(entity);
            this.kinds[i] = kind;
            if (kind.fence) {
                synchronized (this) {
                    if (this.fenceCount == this.fences.length) {
                        this.fences = Arrays.copyOf(this.fences, this.fenceCount * 2);
                    }
                    this.fences[this.fenceCount++] = i;
                }
            }
            final double x = entity.getX();
            final double z = entity.getZ();
            this.x[i] = (float)x;
            this.z[i] = (float)z;
            if (kind.group != Kind.STILL) {
                final int cell = this.makeCell(key(Mth.floor(x) >> 3, Mth.floor(z) >> 3), member);
                this.cellOf[i] = cell;
                this.nextInCell[i] = (int)INTS.getAndSet(this.cellHead, cell, i);
                INTS.getAndAdd(this.cellCount, cell, 1);
            }
            if (kind.group != Kind.PLAYER && !this.ofPlayers) {
                for (long left = kind.member; left != 0L; left &= left - 1L) {
                    final int interest = Long.numberOfTrailingZeros(left);
                    if (interest < interests) {
                        this.interested[interest][(int)INTS.getAndAdd(this.interestedCount, interest, 1)] = i;
                    }
                }
            }
        }
    }

    private static long key(final int x, final int z) {
        return (x & 0x3FFFFFFL) << 26 | z & 0x3FFFFFFL | 1L << 62;
    }

    private int hash(final long key) {
        return (int)(key * 0x9E3779B97F4A7C15L >>> this.cellShift);
    }

    private int makeCell(final long key, final Member member) {
        for (int cell = this.hash(key); ; cell = cell + 1 & this.cellMask) {
            long found = (long)LONGS.getOpaque(this.cellKey, cell);
            if (found == 0L) {
                found = (long)LONGS.compareAndExchange(this.cellKey, cell, 0L, key);
                if (found == 0L) {
                    member.cells.add(cell);
                    return cell;
                }
            }
            if (found == key) {
                return cell;
            }
        }
    }

    private int findCell(final long key) {
        for (int cell = this.hash(key); ; cell = cell + 1 & this.cellMask) {
            final long found = this.cellKey[cell];
            if (found == key) {
                return cell;
            } else if (found == 0L) {
                return -1;
            }
        }
    }

    // ---- second step

    /** Before {@link #resource} is finished. */
    private int resourceOf(final int place) {
        int root = place;
        final Entity entity = this.entities[place];
        if (entity.isPassenger()) {
            final int vehicle = this.placeOf(entity.getRootVehicle());
            if (vehicle >= 0) {
                root = vehicle;
            }
        }
        final int cell = this.cellOf[root];
        return cell >= 0 && this.cellCount[cell] >= DENSE ? this.size + cell : root;
    }

    /** The place of an entity in this pass, or -1. */
    int placeOf(final Entity entity) {
        final int place = entity.weft$turnPlace;
        return place >= 0 && place < this.size && this.entities[place] == entity ? place : -1;
    }

    void use(final int from, final int to, final Member member) {
        for (int i = from; i < to; ++i) {
            final Entity entity = this.entities[i];
            if (entity == null) {
                continue;
            }
            final Kind kind = this.kinds[i];
            final int first = member.uses;
            final int own = member.ownResource = this.resourceOf(i);
            this.resource[i] = own;
            if (own != i) {
                this.add(member, i, own, WRITE);
            }
            if (!kind.fence && (this.ofPlayers || !entity.isPassenger())) { // a passenger does nothing in its own turn
                final int state = kind.stateOf(entity);
                this.states[i] = (byte)state;
                this.touch(i, entity, kind, state, member);
                if (entity.isVehicle()) {
                    for (final Entity rider : entity.getIndirectPassengers()) {
                        final Kind riding = Kind.of(rider);
                        this.touch(i, rider, riding, riding.stateOf(rider), member);
                    }
                }
            }
            this.firstUse[i] = member.slot << INDEX_BITS | first;
            this.useCount[i] = member.uses - first;
        }
    }

    private void add(final Member member, final int turn, final int resource, final int mode) {
        final int index = member.uses;
        if (index == member.useTurn.length) {
            member.growUses();
        }
        ++member.uses;
        member.useTurn[index] = turn << 1 | mode;
        member.useResource[index] = resource;
        final int before = (int)INTS.getAndSet(this.users, resource, member.slot << INDEX_BITS | index);
        member.useNext[index] = before;
        if (before == -1) {
            member.touched.add(resource);
        }
    }

    /** What an entity can touch in this turn, which is its own or that of its vehicle. */
    private void touch(final int turn, final Entity entity, final Kind kind, final int state, final Member member) {
        final int own = member.ownResource;
        final AABB box = entity.getBoundingBox();
        final int meets = this.ofPlayers ? 1 << Kind.PLAYER : kind.meets;
        if (meets != 0) {
            final Vec3 way = entity.getDeltaMovement();
            final double reach = this.ofPlayers ? PLAYERS_APART : kind.reach;
            final double reachX = reach + Math.abs(way.x);
            final double reachY = reach + Math.abs(way.y);
            final double reachZ = reach + Math.abs(way.z);
            final double minX = box.minX - reachX;
            final double minY = box.minY - reachY;
            final double minZ = box.minZ - reachZ;
            final double maxX = box.maxX + reachX;
            final double maxY = box.maxY + reachY;
            final double maxZ = box.maxZ + reachZ;
            final int toX = Mth.floor(maxX + HALF) >> 3;
            final int toZ = Mth.floor(maxZ + HALF) >> 3;
            for (int z = Mth.floor(minZ - HALF) >> 3; z <= toZ; ++z) {
                for (int x = Mth.floor(minX - HALF) >> 3; x <= toX; ++x) {
                    final int cell = this.findCell(key(x, z));
                    if (cell < 0 || this.size + cell == own) {
                        continue;
                    }
                    final boolean dense = this.cellCount[cell] >= DENSE;
                    for (int other = this.cellHead[cell]; other != -1; other = this.nextInCell[other]) {
                        final int group = this.kinds[other].group;
                        if (other == turn || (meets & 1 << group) == 0) {
                            continue;
                        }
                        final Entity touched = this.entities[other];
                        final AABB there = touched.getBoundingBox();
                        if (there.minX > maxX || there.maxX < minX || there.minZ > maxZ || there.maxZ < minZ || there.minY > maxY || there.maxY < minY) {
                            continue;
                        }
                        if (group == Kind.ITEM && kind.group == Kind.LIVING && !(entity instanceof final Mob mob && mob.canPickUpLoot())) {
                            continue;
                        }
                        if (dense) {
                            this.add(member, turn, this.size + cell, WRITE);
                            break;
                        }
                        final int resource = this.resourceOf(other);
                        if (resource != own) {
                            this.add(member, turn, resource, WRITE);
                        }
                    }
                }
            }
        }

        if (this.ofPlayers) {
            return;
        }
        for (long left = LOOKS ? kind.wants[state] & this.present : 0L; left != 0L; left &= left - 1L) {
            final int interest = Long.numberOfTrailingZeros(left);
            final double range = kind.range[state * Interests.MOST + interest] + MOVES;
            final double high = kind.high[state * Interests.MOST + interest] + MOVES;
            final float minX = (float)(box.minX - range - HALF);
            final float minZ = (float)(box.minZ - range - HALF);
            final float maxX = (float)(box.maxX + range + HALF);
            final float maxZ = (float)(box.maxZ + range + HALF);
            final int[] places = this.interested[interest];
            for (int i = 0, count = this.interestedCount[interest]; i < count; ++i) {
                final int other = places[i];
                if (this.x[other] < minX || this.x[other] > maxX || this.z[other] < minZ || this.z[other] > maxZ || other == turn) {
                    continue;
                }
                final double y = this.entities[other].getY();
                if (y > box.maxY + high + 4.0 || y < box.minY - high - 4.0) {
                    continue;
                }
                final int resource = this.resourceOf(other);
                if (resource != own) {
                    this.add(member, turn, resource, READ);
                }
            }
        }

        if (entity instanceof final Mob mob) {
            this.refer(turn, mob.getTarget(), READ, member);
            if (mob.isLeashed()) {
                this.refer(turn, mob.getLeashHolder(), READ, member);
            }
            if ((kind.links & 1 << state) != 0) {
                Links.of(mob, member.known);
                for (int i = 0; i < member.known.size(); ++i) {
                    this.refer(turn, member.known.get(i), READ, member);
                }
                member.known.clear();
            }
            if (LOOKS && (kind.sees & 1 << state) != 0) {
                Links.ofSeen(mob.getBrain(), member.known);
                for (int i = 0; i < member.known.size(); ++i) {
                    this.refer(turn, member.known.get(i), READ, member);
                }
                member.known.clear();
            }
        } else if (entity instanceof final Projectile projectile) {
            this.refer(turn, projectile.cachedOwner, WRITE, member); // an ender pearl keeps the chunks of its owner's list
        }
    }

    private void refer(final int turn, final Entity other, final int mode, final Member member) {
        if (other == null || mode == READ && other instanceof Player) {
            return;
        }
        final int place = this.placeOf(other);
        if (place >= 0 && place != turn) {
            final int resource = this.resourceOf(place);
            if (resource != member.ownResource) {
                this.add(member, turn, resource, mode);
            }
        }
    }

    /** Between the first and the second step, by whoever ends the first one. */
    void endEntering() {
        long present = 0L;
        for (int i = 0; i < Interests.count(); ++i) {
            present |= this.interestedCount[i] > 0 ? 1L << i : 0L;
        }
        this.present = present;
        if (this.fenceCount > 1) {
            Arrays.sort(this.fences, 0, this.fenceCount);
        }
    }

    // ---- third step

    /** The queues of everything that one member was the first to use, and its tiles, which nobody needs any more. */
    void link(final Member first, final Member member) {
        final int[] touched = first.touched.values;
        for (int i = 0, count = first.touched.size; i < count; ++i) {
            final int resource = touched[i];
            int size = 0;
            int[] queue = member.buffer;
            if (resource < this.size) {
                queue[size++] = resource << 1 | WRITE; // itself
            }
            for (int use = this.users[resource]; use != -1; ) {
                final Member finder = this.members[use >>> INDEX_BITS];
                final int index = use & INDEX_MASK;
                if (size == queue.length) {
                    queue = member.buffer = Arrays.copyOf(queue, size * 2);
                }
                queue[size++] = finder.useTurn[index];
                use = finder.useNext[index];
            }
            this.users[resource] = -1;
            sort(queue, size);
            this.linkQueue(queue, size, member);
        }
        final int[] cells = first.cells.values;
        for (int i = 0, count = first.cells.size; i < count; ++i) {
            this.cellKey[cells[i]] = 0L;
            this.cellHead[cells[i]] = -1;
            this.cellCount[cells[i]] = 0;
        }
    }

    private static void sort(final int[] values, final int size) {
        if (size > 24) {
            Arrays.sort(values, 0, size);
            return;
        }
        for (int i = 1; i < size; ++i) {
            final int value = values[i];
            int j = i - 1;
            for (; j >= 0 && values[j] > value; --j) {
                values[j + 1] = values[j];
            }
            values[j + 1] = value;
        }
    }

    private void linkQueue(final int[] queue, final int size, final Member member) {
        int writer = -1;
        int readers = 0; // since the last writer, moved to the front of the queue
        for (int i = 0; i < size; ++i) {
            final int turn = queue[i] >> 1;
            if (i + 1 < size && queue[i + 1] >> 1 == turn) {
                continue; // the same turn again, and the last one of them writes if any does
            }
            if ((queue[i] & 1) == READ) {
                if (writer >= 0) {
                    this.follow(writer, turn, member);
                }
                queue[readers++] = turn;
            } else {
                if (readers > 0) {
                    for (int k = 0; k < readers; ++k) {
                        this.follow(queue[k], turn, member);
                    }
                    readers = 0;
                } else if (writer >= 0) {
                    this.follow(writer, turn, member);
                }
                writer = turn;
            }
        }
    }

    private void follow(final int before, final int after, final Member member) {
        INTS.getAndAdd(this.waits, after, 1);
        final int index = member.follows;
        if (index == member.followTurn.length) {
            member.growFollows();
        }
        ++member.follows;
        member.followTurn[index] = after;
        final int next = (int)INTS.getAndSet(this.followers, before, member.slot << INDEX_BITS | index);
        member.followNext[index] = next;
        if (next == -1) {
            member.leaders.add(before);
        }
    }

    int followerTurn(final int node) {
        return this.members[node >>> INDEX_BITS].followTurn[node & INDEX_MASK];
    }

    int nextFollower(final int node) {
        return this.members[node >>> INDEX_BITS].followNext[node & INDEX_MASK];
    }

    // ---- to look at

    /**
     * How long so many threads would need for the turns if each took the first one that nobody holds up. Nobody runs, and no memory is shared: what is lost here is lost because
     * of the order.
     *
     * @param nanos how long each turn has taken
     */
    long simulate(final int threads, final int[] nanos) {
        final int[] waits = Arrays.copyOf(this.waitsBefore, this.size);
        final java.util.PriorityQueue<Integer> ready = new java.util.PriorityQueue<>();
        final java.util.PriorityQueue<long[]> running = new java.util.PriorityQueue<>((first, second) -> Long.compare(first[0], second[0]));
        long now = 0L;
        int fence = 0;
        int from = 0;
        do {
            final int to = fence < this.fenceCount ? this.fences[fence] : this.size;
            for (int turn = from; turn < to; ++turn) {
                if (waits[turn] == 0) {
                    ready.add(turn);
                }
            }
            while (!ready.isEmpty() || !running.isEmpty()) {
                while (!ready.isEmpty() && running.size() < threads) {
                    final int turn = ready.poll();
                    running.add(new long[] {now + nanos[turn], turn});
                }
                final long[] first = running.poll();
                now = first[0];
                this.simulateEnd((int)first[1], waits, to, ready);
            }
            if (to < this.size) {
                now += nanos[to];
                this.simulateEnd(to, waits, 0, ready);
            }
            from = to + 1;
        } while (fence++ < this.fenceCount);
        return now;
    }

    private void simulateEnd(final int turn, final int[] waits, final int to, final java.util.PriorityQueue<Integer> ready) {
        for (int node = this.followers[turn]; node != -1; node = this.nextFollower(node)) {
            final int other = this.followerTurn(node);
            if (--waits[other] == 0 && other < to) {
                ready.add(other);
            }
        }
    }

    /** {@link #waits} before the first turn, only for {@link #simulate}. */
    int[] waitsBefore;

    // ---- while the turns run

    /** Whether one of the two waited for the other, or could not run beside it. */
    boolean knows(final int turn, final int other) {
        final int own = this.resource[turn];
        final int its = this.resource[other];
        return own == its || this.uses(turn, its) || this.uses(other, own);
    }

    private boolean uses(final int turn, final int resource) {
        final int first = this.firstUse[turn];
        final int[] used = this.members[first >>> INDEX_BITS].useResource;
        for (int i = first & INDEX_MASK, end = i + this.useCount[turn]; i < end; ++i) {
            if (used[i] == resource) {
                return true;
            }
        }
        return false;
    }
}
