package weft.net;

import java.util.Arrays;

/**
 * A set of players of one level, by the numbers that {@link PlayerNumbers} gives them. Never changed once written, so any
 * thread may read it, and two entities with the same viewers in the same chunk usually share one object.
 *
 * <p>A number belongs to a connection as long as {@link PlayerNumbers#connections()} returns the same array. Whoever keeps an
 * audience for later keeps that array with it.</p>
 */
public final class Audience {

    public static final Audience NOBODY = new Audience(new long[0]);

    private static final Audience[] SINGLE = new Audience[512];

    static {
        for (int i = 0; i < SINGLE.length; ++i) {
            final long[] bits = new long[(i >> 6) + 1];
            bits[i >> 6] = 1L << i;
            SINGLE[i] = new Audience(bits);
        }
    }

    /** Bit {@code number & 63} of word {@code number >> 6}. No word at the end is 0, so equal sets have equal arrays. */
    final long[] bits;

    private Audience(final long[] bits) {
        this.bits = bits;
    }

    /** Copies the bits. */
    public static Audience of(final long[] bits) {
        int words = bits.length;
        while (words > 0 && bits[words - 1] == 0L) {
            --words;
        }
        return words == 0 ? NOBODY : new Audience(Arrays.copyOf(bits, words));
    }

    /** One player. */
    static Audience only(final int number) {
        if (number >= SINGLE.length) {
            final long[] bits = new long[(number >> 6) + 1];
            bits[number >> 6] = 1L << number;
            return new Audience(bits);
        }
        return SINGLE[number];
    }

    /** The same set, as the other object if that is equal. */
    static Audience of(final long[] bits, final Audience other) {
        return other != null && other.equals(bits) ? other : of(bits);
    }

    private boolean equals(final long[] bits) {
        for (int i = 0; i < bits.length; ++i) {
            if (bits[i] != (i < this.bits.length ? this.bits[i] : 0L)) {
                return false;
            }
        }
        return bits.length >= this.bits.length;
    }

    /** Whether both contain the same players. Look at {@code ==} first. */
    public boolean sameAs(final Audience other) {
        return this == other || Arrays.equals(this.bits, other.bits);
    }

    public boolean contains(final int number) {
        return number >> 6 < this.bits.length && (this.bits[number >> 6] & 1L << number) != 0L;
    }

    public boolean isEmpty() {
        return this.bits.length == 0;
    }

    public int size() {
        int size = 0;
        for (final long word : this.bits) {
            size += Long.bitCount(word);
        }
        return size;
    }

    /** How many words {@link #word} has. */
    public int words() {
        return this.bits.length;
    }

    public long word(final int index) {
        return index < this.bits.length ? this.bits[index] : 0L;
    }
}
