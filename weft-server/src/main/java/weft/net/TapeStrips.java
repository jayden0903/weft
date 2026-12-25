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

    private static TapeStrips loop = new TapeStrips();
    /** Of the loop before that one, see {@link #keep}. */
    private static TapeStrips kept = new TapeStrips();
    static final TapeStrips BLOCKS = new TapeStrips();

    private TapeStrip[] strips = {};
    /** By place in the loop, see {@link TapeStrip#end}. All 0 outside of a pass. */
    private long[] sent = new long[256];
    private int places;
    private boolean started;

    // to look at, main thread: packets for several players, and what goes out one by one
    static long appended;
    private static long singles;
    private static long others;

    private TapeStrips() {
    }

    /** With {@code -Dweft.team.ends=true}: which packets went to one player each. */
    public static final java.util.Map<String, int[]> NAMES = Boolean.getBoolean("weft.team.ends") ? new java.util.TreeMap<>() : null;

    /** @param single null if it is something else than a packet for one player */
    static void step(final net.minecraft.network.protocol.@org.jspecify.annotations.Nullable Packet<?> single) {
        if (single == null) {
            ++others;
            return;
        }
        ++singles;
        if (NAMES != null) {
            ++NAMES.computeIfAbsent(single.getClass().getSimpleName(), any -> new int[1])[0];
        }
    }

    /** Adds what the last loop has sent. */
    public static void countInto(final long[] sums) {
        sums[0] += appended;
        sums[1] += singles;
        sums[2] += others;
    }

    public static String describe(final long[] sums, final double passes) {
        return String.format(java.util.Locale.ROOT, "%.0f packets for several, %.0f for one and %.1f others", sums[0] / passes, sums[1] / passes, sums[2] / passes);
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
        if (!loop.start(level, threads, places)) {
            return false;
        }
        appended = singles = others = 0L;
        return true;
    }

    /** Of the thread with this {@link weft.area.Crew#slot}. */
    public static TapeStrip of(final int slot) {
        return loop.strip(slot);
    }

    /** Any of the threads: what this thread sends from now on belongs to this piece. */
    public static void begin(final TapeStrip strip, final int place) {
        strip.begin(place);
    }

    public static void end(final TapeStrip strip, final int place) {
        loop.ends(strip, place);
    }

    /** When all threads are done: everything goes out, in the order of the loop. */
    public static void close() {
        loop.send();
    }

    /**
     * Instead of {@link #close}: what the last loop has sent goes out with {@link #sendKept}, while the threads run the next loop already. Until then nobody may send anything else.
     *
     * @return false if code of plugins looks at packets, or something looks at the server when it goes out: that may not run beside a loop
     */
    public static boolean keep() {
        final TapeStrips last = loop;
        final Roster roster = last.started ? last.strips[0].roster : null;
        if (roster == null || roster.injections != null || roster.direct.isAny()) {
            return false;
        }
        for (final TapeStrip strip : last.strips) {
            if (strip.looks) {
                return false;
            }
        }
        for (final TapeStrip strip : last.strips) {
            strip.decide();
        }
        loop = kept;
        kept = last;
        return true;
    }

    /** Main thread, which has no strip then. Nothing if there is nothing. */
    public static void sendKept() {
        kept.send();
    }

    /** See {@link ChunkSends#stop}. */
    static void stop() {
        loop.drop();
        kept.drop();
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
            Verify.check("crowd.order.kept", this != loop || !kept.started, () -> "the turns of the entities have not been sent");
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
