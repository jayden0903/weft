package weft.compat.grim;

import io.netty.buffer.ByteBuf;
import io.netty.util.concurrent.EventExecutor;
import io.netty.util.concurrent.FastThreadLocal;
import io.netty.util.internal.ThreadExecutorMap;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.jspecify.annotations.Nullable;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * GrimAC reads every item that is sent to somebody, with its name and its lore. A sword that has been used is another item, but says the same as before, and in a fight
 * each hit changes some armor that everybody sees. Here a text that was read before is found by its bytes, all of them. Nothing can change a text in GrimAC, so all may have the same one.
 *
 * <p>Only for texts of which it is known that nothing but the bytes and the version decides what comes out ({@link #KEYS}): what an item or a player in a text is, it asks
 * the registries of the one who gets it.</p>
 */
public final class Texts implements Runnable {

    public static final Switch SWITCH = Grim.part("texts");

    private static final int SIZE = 2048; // a power of two
    private static final int WAYS = 4;
    private static final int MAX_BYTES = 1024;
    private static final int MAX_DEPTH = 32; // GrimAC takes 512
    private static final int SWEEP_SECONDS = 10;
    private static final int OLD = 3;

    private static final class Entry {

        final long hash;
        final Object version;
        final byte[] bytes;
        final Object text;
        /** Sweeps since the last use, about right is enough. */
        int age;

        Entry(final long hash, final Object version, final byte[] bytes, final Object text) {
            this.hash = hash;
            this.version = version;
            this.bytes = bytes;
            this.text = text;
        }
    }

    /** For all threads. What an entry says never changes, and if two write at once, one of them has to read again. */
    private static final @Nullable Entry[] ENTRIES = new Entry[SIZE];
    private static final AtomicBoolean SWEEPING = new AtomicBoolean();
    private static int turn;

    private static final FastThreadLocal<Texts> HERE = new FastThreadLocal<>() {
        @Override
        protected Texts initialValue() {
            return new Texts();
        }
    };

    private final byte[] bytes = new byte[MAX_BYTES];
    /** Of the text that was asked for last. */
    private int length;
    private long hash;
    private int free;

    private Texts() {
    }

    /**
     * The text that starts at the next byte, if it was read before; then its bytes count as read.
     *
     * @return null if it has to be read
     */
    public static @Nullable Object find(final Object buffer, final Object version) {
        if (!SWITCH.on() || !(buffer instanceof final ByteBuf from)) {
            return null;
        }
        final Texts here = HERE.get();
        final int start = from.readerIndex(), there = Math.min(from.readableBytes(), MAX_BYTES);
        from.getBytes(start, here.bytes, 0, there);
        final int length = here.length = length(here.bytes, there);
        if (length < 0) {
            return null;
        }
        final long hash = here.hash = Reads.hash(here.bytes, length);
        final int place = (int) (hash >>> 20) & SIZE - WAYS;
        here.free = -1;
        for (int i = place; i < place + WAYS; ++i) {
            final Entry entry = ENTRIES[i];
            if (entry == null) {
                here.free = i;
            } else if (entry.hash == hash && entry.version == version && Arrays.equals(entry.bytes, 0, entry.bytes.length, here.bytes, 0, length)) {
                entry.age = 0;
                from.readerIndex(start + length);
                return entry.text;
            }
        }
        if (here.free < 0) {
            here.free = place + (turn++ & WAYS - 1);
        }
        return null;
    }

    /** Directly after {@link #find} has found nothing and the text was read without an error. */
    public static void keep(final Object buffer, final int start, final Object version, final @Nullable Object text) {
        final Texts here = HERE.get();
        final int length = here.length;
        here.length = -1;
        if (text == null || length < 0 || !(buffer instanceof final ByteBuf from) || from.readerIndex() - start != length || !SWITCH.on()) {
            return;
        }
        if (SWEEPING.compareAndSet(false, true) && !here.later()) {
            SWEEPING.set(false);
            return;
        }
        ENTRIES[here.free] = new Entry(here.hash, version, Arrays.copyOf(here.bytes, length), text);
    }

    public static int start(final Object buffer) {
        return buffer instanceof final ByteBuf from ? from.readerIndex() : 0;
    }

    /** Verify mode, both have been read from {@code start} on. */
    public static void check(final Object found, final int end, final Object read, final Object buffer) {
        Verify.check("grim.texts", found.equals(read) && end == ((ByteBuf) buffer).readerIndex(), () -> found + ", but it is " + read);
    }

    public static final boolean CHECK = Weft.VERIFY;

    private boolean later() {
        final EventExecutor loop = ThreadExecutorMap.currentExecutor();
        if (loop == null) {
            return false;
        }
        try {
            loop.schedule(this, SWEEP_SECONDS, TimeUnit.SECONDS);
            return true;
        } catch (final RejectedExecutionException e) {
            return false; // the server stops
        }
    }

    /** Forgets what nobody has asked for lately. */
    @Override
    public void run() {
        boolean left = false;
        for (int i = 0; i < SIZE; ++i) {
            final Entry entry = ENTRIES[i];
            if (entry != null) {
                if (++entry.age > OLD) {
                    ENTRIES[i] = null;
                } else {
                    left = true;
                }
            }
        }
        if (!left || !this.later()) {
            SWEEPING.set(false);
        }
    }

    /** GrimAC has just been loaded, its classes are others now. */
    static void forget() {
        Arrays.fill(ENTRIES, null);
    }

    // ---- how long a text is

    /** Everything that may stand in a text. An empty name stands around a text without a style in a list. */
    private static final List<String> KEYS = List.of("", "text", "extra", "color", "shadow_color", "bold", "italic", "underlined", "strikethrough", "obfuscated", "insertion", "font", "translate",
        "fallback", "with", "keybind");
    private static final int[] FIXED = {-1, 1, 2, 4, 8, 4, 8}; // bytes of a tag, by its type
    private static final long[] KNOWN = new long[64];

    static {
        for (final String key : KEYS) {
            int place = place(key.hashCode());
            while (KNOWN[place] != 0L) {
                place = place + 1 & KNOWN.length - 1;
            }
            KNOWN[place] = known(key.hashCode(), key.length());
        }
    }

    private static int place(final int hash) {
        return hash * 0x9E3779B9 >>> 26;
    }

    private static long known(final int hash, final int length) {
        return (long) length + 1L << 32 | hash & 0xFFFFFFFFL;
    }

    /** Of the tag that starts the array, -1 if there is no whole one or something in it is not known. */
    static int length(final byte[] bytes, final int to) {
        if (to == 0 || bytes[0] != 8 && bytes[0] != 10) {
            return -1;
        }
        return skip(bytes[0], bytes, 1, to, 0);
    }

    private static int skip(final int type, final byte[] bytes, int at, final int to, final int depth) {
        if (type <= 0 || type > 12 || depth > MAX_DEPTH) {
            return -1;
        }
        if (type < FIXED.length) {
            at += FIXED[type];
            return at <= to ? at : -1;
        }
        if (type == 8) {
            return text(bytes, at, to);
        }
        if (type == 10) {
            while (at < to) {
                final int next = bytes[at++];
                if (next == 0) {
                    return at;
                }
                final int name = at;
                at = text(bytes, at, to);
                if (at < 0 || !isKnown(bytes, name + 2, at) || (at = skip(next, bytes, at, to, depth + 1)) < 0) {
                    return -1;
                }
            }
            return -1;
        }
        if (type == 9) {
            if (to - at < 5) {
                return -1;
            }
            final int of = bytes[at], count = number(bytes, at + 1);
            at += 5;
            if (count < 0 || count > to - at || of == 0 && count != 0) {
                return -1;
            }
            for (int i = 0; i < count; ++i) {
                if ((at = skip(of, bytes, at, to, depth + 1)) < 0) {
                    return -1;
                }
            }
            return at;
        }
        return -1; // arrays of numbers, which no text has
    }

    private static int text(final byte[] bytes, final int at, final int to) {
        if (to - at < 2) {
            return -1;
        }
        final int end = at + 2 + ((bytes[at] & 255) << 8 | bytes[at + 1] & 255);
        return end <= to ? end : -1;
    }

    private static int number(final byte[] bytes, final int at) {
        return bytes[at] << 24 | (bytes[at + 1] & 255) << 16 | (bytes[at + 2] & 255) << 8 | bytes[at + 3] & 255;
    }

    private static boolean isKnown(final byte[] bytes, final int from, final int to) {
        int hash = 0;
        for (int i = from; i < to; ++i) {
            hash = 31 * hash + bytes[i];
        }
        final long key = known(hash, to - from);
        for (int place = place(hash); KNOWN[place] != 0L; place = place + 1 & KNOWN.length - 1) {
            if (KNOWN[place] == key) {
                return true;
            }
        }
        return false;
    }
}
