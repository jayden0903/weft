package weft.net;

import io.netty.channel.EventLoop;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import weft.Weft;

/** Reads the {@link Tape tapes} for the connections of one event loop. Everything but {@link #add} and {@link #open} runs on that event loop. */
final class TapeReader {

    /** How far this event loop is on one of the tapes. */
    static final class Cursor {

        final Tape tape;
        private Tape.Segment segment;
        private int index;
        private long position;
        /** A task that reads up to here is in the queue already, or has run. For {@link LoopQueue}. */
        volatile long noted;

        Cursor(final Tape tape) {
            this.tape = tape;
            this.segment = tape.start();
            this.position = this.segment.first;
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
    final Runnable flushAll = () -> {
        for (int i = this.connections.size() - 1; i >= 0; --i) { // backwards: one that is closed by its flush leaves the list
            if (i < this.connections.size()) {
                this.connections.get(i).flush();
            }
        }
    };
    /** The same, and nothing here refers to old packets and players any more. */
    final Runnable clean = () -> {
        this.flushAll.run();
        for (final Cursor cursor : this.cursors) {
            if (cursor.index == cursor.segment.size) {
                cursor.segment = cursor.segment.next;
                cursor.index = 0;
            }
        }
        this.roster = this.otherRoster = null;
        this.own = this.otherOwn = new long[0];
    };
    final Runnable flushDirty = () -> {
        for (int i = this.connections.size() - 1; i >= 0; --i) {
            if (i < this.connections.size() && this.connections.get(i).dirty) {
                this.connections.get(i).flush();
            }
        }
    };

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

    /** Any thread that makes a {@link Roster}. */
    void add(final TapeConnection connection) {
        ++this.added;
        this.loop.execute(() -> {
            this.connections.add(connection);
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
                cursor.segment = cursor.segment.next;
                cursor.index = 0;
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
