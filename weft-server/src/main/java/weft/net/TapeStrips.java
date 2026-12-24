package weft.net;

import java.util.Arrays;
import net.minecraft.server.level.ServerLevel;
import weft.Verify;
import weft.Weft;

/**
 * The {@link TapeStrip}s of all threads that run a loop together, and which piece of the loop has sent what. Used by the main thread. There is one for the loop that all threads have at the moment, and one
 * for the {@link ChangedBlocks} that some of them make beside it.
 */
public final class TapeStrips {

    private static final TapeStrips LOOP = new TapeStrips();
    static final TapeStrips BLOCKS = new TapeStrips();

    private TapeStrip[] strips = {};
    /** By place in the loop, see {@link TapeStrip#end}. All 0 outside of a pass. */
    private long[] sent = new long[256];
    private int places;
    private boolean started;

    private TapeStrips() {
    }

    /**
     * Before the threads start: from now on everything they send in a piece of the loop waits for {@link #close}.
     *
     * @param level   whose players get most of it
     * @param threads how many, with the main thread
     * @param places  how many pieces the loop has
     * @return false if everybody has to send at once, on one thread
     */
    public static boolean open(final ServerLevel level, final int threads, final int places) {
        return LOOP.start(level, threads, places);
    }

    /** Of the thread with this {@link weft.area.Crew#slot}. */
    public static TapeStrip of(final int slot) {
        return LOOP.strip(slot);
    }

    /** Any of the threads: what this thread sends from now on belongs to this piece. */
    public static void begin(final TapeStrip strip, final int place) {
        strip.begin(place);
    }

    public static void end(final TapeStrip strip, final int place) {
        LOOP.ends(strip, place);
    }

    /** When all threads are done: everything goes out, in the order of the loop. */
    public static void close() {
        LOOP.send();
    }

    /** See {@link ChunkSends#stop}. */
    static void stop() {
        LOOP.drop();
        BLOCKS.drop();
    }

    // ---- the same for one of them

    private void drop() {
        if (this.started) {
            this.started = false;
            --TapeStrip.open;
            this.clear();
        }
    }

    private void clear() {
        Arrays.fill(this.sent, 0, this.places, 0L);
        for (final TapeStrip strip : this.strips) {
            strip.clear();
        }
    }

    boolean start(final ServerLevel level, final int threads, final int places) {
        if (this.started || !Tape.MAIN.isTicking()) {
            return false;
        }
        if (this.strips.length < threads) {
            final int before = this.strips.length;
            this.strips = Arrays.copyOf(this.strips, threads);
            for (int i = before; i < threads; ++i) {
                this.strips[i] = new TapeStrip(i);
            }
        }
        if (this.sent.length < places) {
            this.sent = new long[Math.max(places, this.sent.length * 2)];
        }
        this.places = places;
        final PlayerNumbers numbers = level.getChunkSource().chunkMap.weft$numbers;
        final Roster roster = Tape.prepare(numbers);
        for (int i = 0; i < threads; ++i) {
            this.strips[i].numbers = numbers;
            this.strips[i].roster = roster;
        }
        this.started = true;
        ++TapeStrip.open;
        return true;
    }

    TapeStrip strip(final int slot) {
        return this.strips[slot];
    }

    void ends(final TapeStrip strip, final int place) {
        final long range = strip.end();
        if (range != 0L) {
            this.sent[place] = range;
        }
    }

    void send() {
        if (!this.started) {
            return;
        }
        this.started = false;
        --TapeStrip.open;
        if (Weft.VERIFY) {
            Verify.check("crowd.order.strips", !TapeStrip.waits && (this == BLOCKS || !ChangedBlocks.isWaiting()), () -> "chunks or changed blocks are late");
        }
        try {
            for (int place = 0; place < this.places; ++place) {
                final long range = this.sent[place];
                if (range != 0L) {
                    this.sent[place] = 0L;
                    this.strips[(int)(range >>> 48) - 1].send(Tape.MAIN, (int)(range >>> 24) & 0xFFFFFF, (int)range & 0xFFFFFF);
                }
            }
        } finally {
            this.clear();
        }
    }
}
