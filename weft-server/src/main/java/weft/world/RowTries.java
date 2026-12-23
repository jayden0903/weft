package weft.world;

import java.util.Arrays;

/**
 * What is to happen in some rows of the {@link TickTable}, in the order in which it happens. Each entry has its own random seed and the answer
 * of a try, see {@link ChunkPreview}. Written by one thread, then read by the main thread.
 */
final class RowTries implements RandomTicks.Rolls {

    /** Whether it is known now that nothing happens in an entry. */
    @FunctionalInterface
    interface Quiet {
        boolean isQuiet(int row, byte answer);
    }

    int size;
    int[] rows = new int[16];
    int[] kinds = new int[16]; // the roll of a random tick, or the category of a spawn attempt
    long[] seeds = new long[16];
    byte[] answers = new byte[16];
    private int next; // the entries before it are done

    void clear() {
        this.size = 0;
        this.next = 0;
    }

    @Override
    public void add(final int row, final int kind) {
        if (this.size == this.rows.length) {
            this.rows = Arrays.copyOf(this.rows, 2 * this.size);
            this.kinds = Arrays.copyOf(this.kinds, 2 * this.size);
            this.seeds = Arrays.copyOf(this.seeds, 2 * this.size);
            this.answers = Arrays.copyOf(this.answers, 2 * this.size);
        }
        this.rows[this.size] = row;
        this.kinds[this.size] = kind;
        this.answers[this.size++] = ChunkPreview.MAYBE;
    }

    /** The index of the first entry of this row or a later one. All rows before it are done. */
    int begin(final int row) {
        while (this.next < this.size && this.rows[this.next] < row) {
            ++this.next;
        }
        return this.next;
    }

    /** The first of the rows {@code from}..{@code end} - 1 with an entry that is not quiet now, or {@code end}. */
    int nextLoud(final int from, final int end, final Quiet quiet) {
        // a look ahead only: until their turn comes, something may still happen that they depend on
        for (int i = this.begin(from); i < this.size; ++i) {
            if (!quiet.isQuiet(this.rows[i], this.answers[i])) {
                return Math.min(this.rows[i], end);
            }
        }
        return end;
    }
}
