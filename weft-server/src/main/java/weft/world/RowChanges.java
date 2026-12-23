package weft.world;

import java.util.Arrays;

/**
 * The rows of the {@link TickTable} whose chances changed after their rolls were drawn. The rolls were made with the wrong chances, so
 * they are thrown away without having been used, and the row rolls again at its turn. If it changes during its turn, that happens to the rolls that are left.
 */
final class RowChanges {

    private int[] rows = new int[16];
    private int size;
    private int turn = -1;
    private boolean duringTurn;

    void clear() {
        this.size = 0;
        this.turn = -1;
    }

    void add(final int row) {
        if (row == this.turn) {
            this.duringTurn = true;
        } else if (row > this.turn && !this.contains(row)) {
            if (this.size == this.rows.length) {
                this.rows = Arrays.copyOf(this.rows, 2 * this.size);
            }
            this.rows[this.size++] = row;
        }
    }

    private boolean contains(final int row) {
        for (int i = 0; i < this.size; ++i) {
            if (this.rows[i] == row) {
                return true;
            }
        }
        return false;
    }

    /** The first changed row of {@code from}..{@code end} - 1, or {@code end}. */
    int next(final int from, final int end) {
        int found = end;
        for (int i = 0; i < this.size; ++i) {
            if (this.rows[i] >= from && this.rows[i] < found) {
                found = this.rows[i];
            }
        }
        return found;
    }

    /** From now on until the next call the changes of this row count for the rolls that are left. Returns whether it has to roll again. */
    boolean begin(final int row) {
        this.turn = row;
        this.duringTurn = false;
        return this.contains(row);
    }

    boolean duringTurn() {
        return this.duringTurn;
    }
}
