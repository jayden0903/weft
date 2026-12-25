package weft.team;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.util.Arrays;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

/**
 * Which turns of a pass have to keep the order of the list. Made before the first turn runs.
 *
 * <p>A turn <b>uses</b> things: itself, whoever it can push, hit or carry (writes), whoever it looks for or refers to (reads). Everything has a queue of those who use
 * it, in the order of the list: a writer waits for all before it, a reader for the last writer before it. So also two mobs keep their order that
 * can not touch each other but both push a third one between them.</p>
 *
 * <p>A place, the index in the list, stands for the entity there. An entity with a vehicle is the vehicle. A tile of 8 x 8 blocks with many entities is one thing: everybody
 * in it and next to it stands in one queue, instead of a queue for each of them.</p>
 *
 * <p>Three steps, and a step begins when the one before it is finished: {@link #enter} puts everybody into a table of tiles, {@link #use} finds what each turn uses,
 * {@link #link} makes numbers and lists out of it: how many a turn {@link #waits} for, and who follows it. The first and the last are so short that one thread is faster than
 * several that have to share what they write.</p>
 */
abstract class Plan {

    static final VarHandle INTS = MethodHandles.arrayElementVarHandle(int[].class);

    /** So many entities in a tile make it one thing. */
    static final int DENSE = Integer.getInteger("weft.team.dense", 12);

    static final int READ = 0;
    static final int WRITE = 1;

    static final int INDEX_BITS = 25;
    static final int INDEX_MASK = (1 << INDEX_BITS) - 1;

    /** Numbers of a tile in {@link #tiles}: its place, 0 for none; the last one that was entered, from 1; the same for those that touch nobody; how many can be touched. */
    static final int TILE = 2; // as a power of two
    static final int KEY = 0;
    static final int HEAD = 1;
    static final int STILL = 2;
    static final int COUNT = 3;
    /** To the next place in the table if a tile is taken by another one. */
    private static final int STEP = 0x155;

    static final Entity[] NOBODY = {};

    private int capacity;
    int size;
    /** Null where nobody is any more. */
    Entity[] entities = NOBODY;
    Kind[] kinds = {};
    /** What the entity at this place is in the queues: its place, that of its vehicle, or {@link #size} and more for a tile. */
    int[] resource;

    /** The second step in pieces. Each has the uses of its places, whoever has found them. */
    private Member[] pieces = {};
    int pieceCount;
    private int[] firstUse;
    private int[] useCount;

    // the run
    int[] waits;
    int[] begun;
    int[] followers;
    /** Who has linked them. */
    private Member linker;
    /** The places in the order in which the threads take them, without those that wait for somebody. */
    int[] run;
    /** For each thread where its part of {@link #run} ends. */
    int[] ends = {};

    // tiles. Those beside each other are beside each other
    int[] tiles;
    private int tileMask;
    private int tileBits;
    /** The one that was entered before it into the same tile, or -1. */
    int[] next;
    /** For each thing the last use that was entered. */
    private int[] users;

    int[] fences = new int[16];
    int fenceCount;
    /** Turns that only the main thread may take. */
    final LoudTurns loud = new LoudTurns();

    /**
     * Main thread. Everything is as it has to be at the start of a pass: whatever a pass writes and the next one does not overwrite it cleans up itself.
     *
     * @param places so many of them, as a power of two, are a piece of the second step
     * @param part   of the quiet turns for the main thread, see {@link LoudTurns.Share}
     */
    void prepare(final int size, final int threads, final int places, final double part) {
        if (this.capacity < size) {
            final int capacity = this.capacity = Math.max(1024, Mth.smallestEncompassingPowerOfTwo(size + (size >> 1)));
            this.resource = new int[capacity];
            this.firstUse = new int[capacity];
            this.useCount = new int[capacity];
            this.waits = new int[capacity];
            this.begun = new int[capacity];
            this.followers = new int[capacity];
            this.run = new int[capacity];
            this.next = new int[capacity];
            final int count = capacity * 4;
            this.tiles = new int[count << TILE];
            this.tileMask = count - 1;
            this.tileBits = Integer.numberOfTrailingZeros(count) + 1 >> 1;
            this.users = new int[capacity + count];
            Arrays.fill(this.users, -1);
        }
        if (Record.TOUCHES) {
            Record.newPlan();
        }
        this.size = size;
        this.loud.prepare(size, this.capacity, part);
        this.fenceCount = 0;
        this.pieceCount = size + (1 << places) - 1 >> places;
        if (this.pieces.length < this.pieceCount) {
            this.pieces = Arrays.copyOf(this.pieces, this.pieceCount);
        }
        this.firsts.size = 0;
        for (int i = 0; i < this.pieceCount; ++i) {
            if (this.pieces[i] == null) {
                this.pieces[i] = new Member(i);
            }
            this.pieces[i].uses = 0;
        }
        if (this.ends.length < threads) {
            this.ends = new int[threads];
        }
    }

    /** After a failure in the middle of a pass. */
    void forget() {
        this.entities = NOBODY;
        this.kinds = new Kind[0];
        this.capacity = 0;
    }

    /** Keeps nobody in memory for longer than a pass. */
    abstract void release();

    /** The place of an entity in this pass, or -1. */
    abstract int placeOf(Entity entity);

    /** The state of a mob in its turn, see {@link Kind}. Until that begins. */
    abstract int stateOf(int place);

    /** Notes for {@link #hasBegun} that a turn begins, and who has it. */
    abstract void begins(int place, Member member);

    /** Whether a turn has begun or is over. */
    abstract boolean hasBegun(int place);

    // ---- the steps

    /** So many pieces of {@link #look} there are before the first step. */
    int looks() {
        return 0;
    }

    /** By all threads: reads what the first step needs of the entities of a piece. Each of them is a wait for the memory, and one thread would have all of them one after the other. */
    void look(final int piece) {
    }

    /** The first one. One thread. */
    abstract void enter(Member member);

    /** The second one. By all threads: each takes pieces until there are none. */
    void use(final int piece) {
        this.use(piece, this.pieces[piece]);
    }

    abstract void use(int piece, Member member);

    /**
     * The third one. One thread.
     *
     * @param threads who are going to take part
     */
    abstract void link(Member member, int threads);

    /** Before the first step enters anybody. */
    final void clear(final int size) {
        Arrays.fill(this.waits, 0, size, 0);
        Arrays.fill(this.followers, 0, size, -1);
        Arrays.fill(this.begun, 0, size, 0);
        Arrays.fill(this.useCount, 0, size, 0);
    }

    final void fence(final int place) {
        if (this.fenceCount == this.fences.length) {
            this.fences = Arrays.copyOf(this.fences, this.fenceCount * 2);
        }
        this.fences[this.fenceCount++] = place;
    }

    /** How often the team has to stop for fences: those that follow each other directly are one stop. */
    final int stops() {
        int stops = 0;
        for (int i = 0; i < this.fenceCount; ++i) {
            stops += i == 0 || this.fences[i] != this.fences[i - 1] + 1 ? 1 : 0;
        }
        return stops;
    }

    /** Notes a use. {@link #linkUses} makes the queues. */
    static void add(final Member member, final int turn, final int resource, final int mode) {
        final int index = member.uses;
        if (index == member.useTurn.length) {
            member.growUses();
        }
        ++member.uses;
        member.useTurn[index] = turn << 1 | mode;
        member.useResource[index] = resource;
        if (Record.TOUCHES) {
            Record.use(turn, resource, mode);
        }
    }

    /** These are the uses of a turn, the last ones that were noted. */
    final void uses(final int turn, final int piece, final int first, final int count) {
        this.firstUse[turn] = piece << INDEX_BITS | first;
        this.useCount[turn] = count;
    }

    // ---- tiles

    private static int keyOf(final int x, final int z) {
        return x << 16 | z & 0x7FFF | 1 << 31; // two tiles so far from each other that they have the same one can as well be one
    }

    private int slotOf(final int x, final int z) {
        return (x & (1 << this.tileBits) - 1 | z << this.tileBits) & this.tileMask;
    }

    final int makeTile(final int x, final int z, final Member member) {
        final int[] tiles = this.tiles;
        final int key = keyOf(x, z);
        for (int tile = this.slotOf(x, z); ; tile = tile + STEP & this.tileMask) {
            final int found = tiles[tile << TILE];
            if (found == key) {
                return tile;
            } else if (found == 0) {
                tiles[tile << TILE] = key;
                member.cells.add(tile);
                return tile;
            }
        }
    }

    /** Or -1 if nobody is there. */
    final int findTile(final int x, final int z) {
        final int[] tiles = this.tiles;
        final int key = keyOf(x, z);
        for (int tile = this.slotOf(x, z); ; tile = tile + STEP & this.tileMask) {
            final int found = tiles[tile << TILE];
            if (found == key) {
                return tile;
            } else if (found == 0) {
                return -1;
            }
        }
    }

    /** Everybody in a crowded tile stands in one queue. */
    final void joinCrowds(final Member member) {
        final int[] made = member.cells.values;
        for (int i = 0, count = member.cells.size; i < count; ++i) {
            final int tile = made[i] << TILE;
            if (this.tiles[tile + COUNT] >= DENSE) {
                for (int other = this.tiles[tile + HEAD] - 1; other >= 0; other = this.next[other]) {
                    this.resource[other] = this.size + made[i];
                }
            }
        }
    }

    // ---- queues

    /** The uses were found in the order of the list. Read from the last one on, each queue comes out in that order. */
    final void linkUses(final Member member) {
        this.linker = member;
        final int[] users = this.users;
        for (int piece = this.pieceCount - 1; piece >= 0; --piece) {
            final int[] next = this.pieces[piece].useNext;
            final int[] used = this.pieces[piece].useResource;
            for (int index = this.pieces[piece].uses - 1; index >= 0; --index) {
                final int resource = used[index];
                final int before = users[resource];
                next[index] = before;
                users[resource] = piece << INDEX_BITS | index;
                if (before == -1) {
                    member.touched.add(resource);
                }
            }
            member.usesMade += this.pieces[piece].uses;
            member.asked += this.pieces[piece].asked;
            this.pieces[piece].asked = 0L;
        }
        final int[] touched = member.touched.values;
        for (int i = 0, count = member.touched.size; i < count; ++i) {
            final int resource = touched[i];
            int size = 0;
            int[] queue = member.buffer;
            final int itself = resource < this.size ? resource << 1 | WRITE : Integer.MAX_VALUE;
            boolean entered = itself == Integer.MAX_VALUE;
            for (int use = users[resource], following; use != -1; use = following) {
                final Member finder = this.pieces[use >>> INDEX_BITS];
                final int turn = finder.useTurn[use & INDEX_MASK];
                following = finder.useNext[use & INDEX_MASK];
                if (size + 2 > queue.length) {
                    queue = member.buffer = Arrays.copyOf(queue, size * 2);
                }
                if (!entered && turn > itself) {
                    entered = true;
                    queue[size++] = itself;
                }
                queue[size++] = turn;
            }
            if (!entered) {
                queue[size++] = itself;
            }
            users[resource] = -1;
            this.linkQueue(mergeTurns(queue, size), queue, member);
        }
        this.clearTiles(member);
    }

    /** The same if each use is the place of a turn before it, whose end it waits for. */
    final void linkTurns(final Member member) {
        this.linker = member;
        for (int piece = this.pieceCount - 1; piece >= 0; --piece) {
            final Member finder = this.pieces[piece];
            for (int index = finder.uses - 1; index >= 0; --index) {
                this.follow(finder.useResource[index], finder.useTurn[index] >> 1, member);
            }
            member.usesMade += finder.uses;
        }
        this.clearTiles(member);
    }

    private void clearTiles(final Member member) {
        final int[] made = member.cells.values;
        for (int i = 0, count = member.cells.size; i < count; ++i) {
            Arrays.fill(this.tiles, made[i] << TILE, made[i] + 1 << TILE, 0);
        }
    }

    /** One entry for each turn, which writes if any of its entries does. */
    private static int mergeTurns(final int[] queue, final int size) {
        int merged = 1;
        for (int i = 1; i < size; ++i) {
            if (queue[i] >> 1 == queue[merged - 1] >> 1) {
                queue[merged - 1] |= queue[i];
            } else {
                queue[merged++] = queue[i];
            }
        }
        return merged;
    }

    private void linkQueue(final int size, final int[] queue, final Member member) {
        int writer = -1;
        int readers = 0; // since the last writer, moved to the front of the queue
        for (int i = 0; i < size; ++i) {
            final int turn = queue[i] >> 1;
            if ((queue[i] & 1) == READ) {
                if (writer >= 0) {
                    this.follow(writer, turn, member);
                }
                queue[readers++] = turn;
                continue;
            }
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

    private void follow(final int before, final int after, final Member member) {
        ++this.waits[after];
        final int index = member.follows;
        if (index == member.followTurn.length) {
            member.growFollows();
        }
        ++member.follows;
        member.followTurn[index] = after;
        member.followNext[index] = this.followers[before];
        this.followers[before] = index;
        if (member.followNext[index] == -1) {
            member.leaders.add(before);
        }
    }

    /** After {@link #link}: these reach the same one, and keep their order for that. Turn and mode of each. */
    final void linkMore(final int[] queue, final int size) {
        Arrays.sort(queue, 0, size);
        this.linkQueue(mergeTurns(queue, size), queue, this.linker);
    }

    /** Some wait now who did not when the turns were shared out. */
    final void leaveOut(final int threads) {
        int running = 0;
        for (int thread = 0, i = 0; thread < threads; ++thread) {
            for (final int end = this.ends[thread]; i < end; ++i) {
                if (this.waits[this.run[i]] == 0) {
                    this.run[running++] = this.run[i];
                }
            }
            this.ends[thread] = running;
        }
        int kept = 0;
        for (int i = 0; i < this.firsts.size; ++i) {
            if (this.waits[this.firsts.values[i]] == 0) {
                this.firsts.values[kept++] = this.firsts.values[i];
            }
        }
        this.firsts.size = kept;
    }

    final int followerTurn(final int node) {
        return this.linker.followTurn[node];
    }

    final int nextFollower(final int node) {
        return this.linker.followNext[node];
    }

    // ---- who runs what

    /** The first of two turns that wait for nobody any more. */
    boolean isBefore(final int one, final int other) {
        return one < other;
    }

    /** Whether somebody whom one of the last turns has freed goes before the own share of a thread. */
    boolean isDeep() {
        return false;
    }

    /**
     * Each thread gets the same number of turns side by side on the map. So they are nearly the same ones in every tick, whose memory it still has, and mobs that touch each other mostly
     * belong to one thread. The main thread gets fewer if it has loud ones to do.
     */
    final void share(final int[] order, final int count, final int threads) {
        this.loud.collect(this.size);
        if (this.loud.count != 0) {
            this.shareBesideLoud(order, count, threads);
            return;
        }
        int running = 0;
        int thread = 0;
        int end = count / threads;
        for (int i = 0; i < count; ++i) {
            while (i >= end && thread < threads - 1) {
                this.ends[thread++] = running;
                end = (int)((long)count * (thread + 1) / threads);
            }
            if (this.waits[order[i]] == 0) {
                this.run[running++] = order[i];
            }
        }
        while (thread < threads) {
            this.ends[thread++] = running;
        }
    }

    /** The same if the main thread comes later than the others: only this part of the turns is for it. */
    final void shareLater(final int[] order, final int count, final int threads, final double part) {
        this.loud.collect(this.size);
        final int own = threads == 1 ? count : (int)(count * Math.min(part, 1.0 / threads));
        int running = 0;
        for (int thread = 0, i = 0; thread < threads; ++thread) {
            for (final int end = thread == 0 ? own : own + (int)((long)(count - own) * thread / (threads - 1)); i < end; ++i) {
                if (this.waits[order[i]] == 0) {
                    this.run[running++] = order[i];
                }
            }
            this.ends[thread] = running;
        }
    }

    private static final Member.Ints NO_TURNS = new Member.Ints();

    /** Turns that wait for nobody and should begin before all others, in this order. They are not in the shares. */
    final Member.Ints firsts = new Member.Ints();

    /** After {@link #link}: {@link #firsts}. */
    Member.Ints first(final int threads) {
        return this.firsts;
    }

    /** Turns that wait for something else than other turns as well. Whoever does that tells them when it is over. */
    Member.Ints held() {
        return NO_TURNS;
    }

    private void shareBesideLoud(final int[] order, final int count, final int threads) {
        final LoudTurns loud = this.loud;
        loud.hurry(this);
        int running = 0;
        for (int thread = 0, from = 0; thread < threads; ++thread) {
            final int end = loud.end(thread, count, threads);
            for (int first = 1; first >= 0; --first) {
                for (int i = from; i < end; ++i) {
                    final int turn = order[i];
                    if (this.waits[turn] == 0 && loud.how[turn] == LoudTurns.QUIET && loud.isFirst(turn) == (first == 1)) {
                        this.run[running++] = turn;
                    }
                }
            }
            this.ends[thread] = running;
            from = end;
        }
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

    /** Who waits for whom: the earlier place in the upper half of each pair. */
    record Orders(int count, long[] pairs) {
    }

    /** Only to look at, when the turns are over. */
    Orders orders() {
        long[] pairs = new long[256];
        int count = 0;
        for (int turn = 0; turn < this.size; ++turn) {
            for (int node = this.followers[turn]; node != -1; node = this.nextFollower(node)) {
                if (count == pairs.length) {
                    pairs = Arrays.copyOf(pairs, count * 2);
                }
                pairs[count++] = (long)turn << 32 | this.followerTurn(node);
            }
        }
        return new Orders(count, pairs);
    }

    /** {@link #waits} before the first turn, only for {@link #simulate}. */
    int[] waitsBefore;

    void describeUses(final int turn, final StringBuilder out) {
        final int first = this.firstUse[turn];
        final Member member = this.pieces[first >>> INDEX_BITS];
        for (int i = first & INDEX_MASK, end = i + this.useCount[turn]; i < end; ++i) {
            out.append((member.useTurn[i] & 1) == WRITE ? 'w' : 'r').append(member.useResource[i]).append(' ');
        }
    }

    // ---- while the turns run

    /** Whether one of the two waited for the other, or could not run beside it. */
    boolean knows(final int turn, final int other) {
        final int own = this.resource[turn];
        final int its = this.resource[other];
        return own == its || this.uses(turn, its) || this.uses(other, own);
    }

    /** The same for an entity that has no turn in this pass. */
    boolean mayWrite(final int turn, final Entity other) {
        return false;
    }

    /** Whether the other one is something that this turn may write, so that whoever writes or reads it too keeps the order of the list with this turn. */
    boolean mayWrite(final int turn, final int other) {
        final int its = this.resource[other];
        if (this.resource[turn] == its) {
            return true;
        }
        final int first = this.firstUse[turn];
        final Member finder = this.pieces[first >>> INDEX_BITS];
        for (int i = first & INDEX_MASK, end = i + this.useCount[turn]; i < end; ++i) {
            if (finder.useResource[i] == its) {
                return (finder.useTurn[i] & 1) == WRITE;
            }
        }
        return false;
    }

    /** How a turn uses something, or -1. */
    final int modeOf(final int turn, final int resource) {
        if (this.useCount[turn] == 0) {
            return -1;
        }
        final int first = this.firstUse[turn];
        final Member finder = this.pieces[first >>> INDEX_BITS];
        int mode = -1;
        for (int i = first & INDEX_MASK, end = i + this.useCount[turn]; i < end; ++i) {
            if (finder.useResource[i] == resource) {
                mode = Math.max(mode, finder.useTurn[i] & 1);
            }
        }
        return mode;
    }

    private boolean uses(final int turn, final int resource) {
        final int first = this.firstUse[turn];
        final int[] used = this.pieces[first >>> INDEX_BITS].useResource;
        for (int i = first & INDEX_MASK, end = i + this.useCount[turn]; i < end; ++i) {
            if (used[i] == resource) {
                return true;
            }
        }
        return false;
    }
}
