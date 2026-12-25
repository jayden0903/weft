package weft.net;

import io.netty.channel.EventLoop;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import weft.Weft;

/** Reads the {@link Tape tapes} for the connections of one event loop. Everything but {@link #add} and {@link #open} runs on that event loop. */
final class TapeReader {

    /** How far this event loop is on one of the tapes. */
    static final class Cursor {

        final Tape tape;
        private Tape.Segment segment;
        private int index;
        private long position;
        /** Nothing before this position is read any more. */
        private volatile long passed;
        /** A task that reads up to here is in the queue already, or has run. For {@link LoopQueue}. */
        volatile long noted;

        Cursor(final Tape tape) {
            this.tape = tape;
            this.segment = tape.start();
            this.position = this.passed = this.segment.first;
        }

        /** The next segment, when this one has been read. */
        private void turn() {
            this.segment = this.segment.next;
            this.index = 0;
            this.passed = this.segment.first;
        }
    }

    private static final List<TapeReader> ALL = new ArrayList<>(); // with the lock of Tape.class

    EventLoop loop; // set before anyone sees this object
    final LoopQueue queue;
    /** By {@link Tape#index}. Never changed once written. */
    volatile Cursor[] cursors;

    /** Counts up, never 0 while packets are read. */
    long drain;
    // for the packets of one connection, see TapeConnection#ahead
    int[] nextPackets = new int[256];
    int[] nextEntities = new int[256];
    final List<TapeConnection> touched = new ArrayList<>(); // in this drain
    private final List<TapeConnection> connections = new ArrayList<>();
    private volatile int size;
    private volatile int added; // with the lock of Roster.class
    private volatile int registered;

    // which of the players of a roster are here
    private Roster roster;
    private long[] own = new long[0];
    private Roster otherRoster; // the one before, for two levels that take turns
    private long[] otherOwn = new long[0];

    // Tasks for the event loop. What was on the tape when they were added has been read before they run, see LoopQueue. They must
    // not read on from there: the queue may hold packets that were sent in between.
    private final Runnable flushAll = () -> this.flushNow(true);
    /** The same, and nothing here refers to old packets and players any more. */
    private final Runnable clean = () -> {
        this.flushNow(true);
        for (final Cursor cursor : this.cursors) {
            if (cursor.index == cursor.segment.size) {
                cursor.turn();
            }
        }
        this.roster = this.otherRoster = null;
        this.own = this.otherOwn = new long[0];
    };
    private final Runnable flushDirty = () -> this.flushNow(false);

    /**
     * An event loop that is behind has the next flush in its queue already. Then this one is left to it: the socket gets one large piece
     * instead of two small ones, and the time goes into catching up. How far away the next one is nobody knows, so the queue looks at the clock before every
     * task as long as something is left out, see {@link #flushLate}: it is late by {@link #PATIENCE} at most, and by the one task that runs at that moment.
     */
    private static final weft.Switch MERGE = weft.Switch.of("flush.merge", true);
    private static final long PATIENCE = 30_000_000L; // ns
    /** Flushes in the queue. */
    private final AtomicInteger coming = new AtomicInteger();
    private long flushed = System.nanoTime();
    // what has been left to the next flush
    private boolean leaves; // anything
    private long since; // the first of it
    private boolean round; // a flush of this object, for those who got something from a tape
    private boolean everybody; // or for all connections

    /** Any thread: everything that has been written up to here is flushed. */
    void flushAll(final boolean clean) {
        this.tell(clean ? this.clean : this.flushAll);
    }

    /** Any thread: the same for those who got something from a tape. */
    void flushDirty() {
        this.tell(this.flushDirty);
    }

    /** @param before what this event loop does first */
    void flushAll(final boolean clean, final Runnable before) {
        final Runnable own = clean ? this.clean : this.flushAll;
        this.tell(() -> {
            try {
                before.run();
            } finally {
                own.run();
            }
        });
    }

    private void tell(final Runnable flush) {
        this.coming.getAndIncrement();
        try {
            this.loop.execute(flush);
        } catch (final java.util.concurrent.RejectedExecutionException e) { // the thread has ended
            this.coming.getAndDecrement();
            throw e;
        }
    }

    /** Whether a flush that is due now can be left to one that is in the queue. */
    boolean leavesFlush() {
        if (this.coming.get() <= 0 || !MERGE.on()) {
            return false;
        }
        final long now = System.nanoTime();
        if (now - this.flushed >= PATIENCE) {
            return false;
        }
        if (!this.leaves) {
            this.leaves = true;
            this.since = now;
        }
        return true;
    }

    /** Before every task: what was left to a flush that is still far away in the queue does not wait any longer. */
    void flushLate() {
        if (this.leaves && System.nanoTime() - this.since >= PATIENCE) {
            this.flush();
        }
    }

    /** Whether this connection would have been flushed already if no other flush were in the queue. */
    boolean owesFlush(final TapeConnection connection) {
        return this.leaves && (connection.left || this.everybody || this.round && connection.dirty);
    }

    private void flushNow(final boolean all) {
        this.coming.getAndDecrement();
        this.round = true;
        this.everybody |= all;
        if (!this.leavesFlush()) {
            this.flush();
        }
    }

    private void flush() {
        this.flushed = System.nanoTime();
        final boolean everybody = this.everybody, round = this.round;
        this.leaves = this.round = this.everybody = false;
        for (int i = this.connections.size() - 1; i >= 0; --i) { // backwards: one that is closed by its flush leaves the list
            if (i < this.connections.size()) {
                final TapeConnection connection = this.connections.get(i);
                if (everybody || connection.left || round && connection.dirty) {
                    connection.flush();
                }
            }
        }
    }

    TapeReader(final LoopQueue queue) {
        this.queue = queue;
        synchronized (Tape.class) {
            final Tape[] tapes = Tape.all();
            final Cursor[] cursors = new Cursor[tapes.length];
            for (int i = 0; i < cursors.length; ++i) {
                cursors[i] = new Cursor(tapes[i]);
            }
            this.cursors = cursors;
            ALL.add(this);
        }
    }

    /** With the lock of {@link Tape}, before anybody writes to the new one. */
    static void open(final Tape tape) {
        for (final TapeReader reader : ALL) {
            final Cursor[] cursors = Arrays.copyOf(reader.cursors, tape.index + 1);
            cursors[tape.index] = new Cursor(tape);
            reader.cursors = cursors;
        }
    }

    /** With the lock of {@link Tape}: all readers are past what was written to this one before that position. */
    static long passed(final Tape tape) {
        long out = Long.MAX_VALUE;
        for (final TapeReader reader : ALL) {
            out = Math.min(out, reader.cursors[tape.index].passed);
        }
        return out;
    }

    /** Any thread that makes a {@link Roster}. */
    void add(final TapeConnection connection) {
        ++this.added;
        this.loop.execute(() -> {
            this.connections.add(connection);
            connection.listed();
            this.size = this.connections.size();
            ++this.registered;
            connection.channel.closeFuture().addListener(future -> {
                this.connections.remove(connection);
                this.size = this.connections.size();
            });
        });
    }

    boolean mayHaveConnections() {
        return this.size != 0 || this.added != this.registered;
    }

    /** Gives everybody his packets, up to this position. */
    void read(final Cursor cursor, final long until) {
        if (cursor.position >= until) {
            return;
        }
        ++this.drain;
        while (cursor.position < until) {
            if (cursor.index == cursor.segment.size) {
                cursor.turn();
            }
            ++cursor.position;
            this.deliver(cursor.segment, cursor.index++);
        }
        for (final TapeConnection connection : this.touched) {
            try {
                connection.end();
            } catch (final Throwable e) {
                connection.fail(e);
            }
        }
        this.touched.clear();
    }

    /** One packet for one of the connections that is on no tape, and flushes it. */
    void deliver(final TapeConnection connection, final SharedPacket packet) {
        ++this.drain;
        try {
            connection.deliver(packet, false);
            connection.end();
            connection.flushAnswer();
        } catch (final Throwable e) {
            connection.fail(e);
        }
        this.touched.clear();
    }

    private void deliver(final Tape.Segment segment, final int index) {
        final Roster roster = segment.rosters[index];
        if (roster != this.roster) {
            this.turnTo(roster);
        }
        final Audience audience = segment.audiences[index];
        final SharedPacket packet = segment.packets[index];
        final int from = index == 0 ? 0 : segment.ends[index - 1];
        final int to = segment.ends[index];
        final long[] own = this.own;
        for (int i = 0, words = Math.min(audience.words(), own.length); i < words; ++i) {
            for (long bits = audience.word(i) & own[i]; bits != 0L; bits &= bits - 1L) {
                final int number = (i << 6) + Long.numberOfTrailingZeros(bits);
                final TapeConnection connection = roster.connections[number];
                if (Weft.VERIFY) {
                    final int sent = segment.numbers[index][rank(audience, number)];
                    if (sent != 0) {
                        connection.connection.weft$lazySend.written(sent);
                    }
                }
                try {
                    if (packet == null) {
                        connection.deliver(segment, from, to);
                    } else {
                        connection.deliver(packet);
                    }
                } catch (final Throwable e) { // the others on this event loop have nothing to do with it
                    connection.fail(e);
                }
            }
        }
    }

    private static int rank(final Audience audience, final int number) {
        int rank = Long.bitCount(audience.word(number >> 6) & (1L << number) - 1L);
        for (int i = 0; i < number >> 6; ++i) {
            rank += Long.bitCount(audience.word(i));
        }
        return rank;
    }

    private void turnTo(final Roster roster) {
        final Roster last = this.roster;
        final long[] lastOwn = this.own;
        if (roster == this.otherRoster) {
            this.own = this.otherOwn;
        } else {
            this.own = new long[roster.connections.length + 63 >> 6];
            for (int i = 0; i < roster.connections.length; ++i) {
                if (roster.connections[i] != null && roster.connections[i].reader == this) {
                    this.own[i >> 6] |= 1L << i;
                }
            }
        }
        this.roster = roster;
        this.otherRoster = last;
        this.otherOwn = lastOwn;
    }
}
