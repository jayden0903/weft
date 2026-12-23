package weft.world;

import java.util.ArrayList;
import java.util.List;
import java.util.SplittableRandom;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** Goes through random entries as the {@link ChunkPreview} does, and compares what is done with a plain walk over all rows. */
class RowTriesTest {

    private final SplittableRandom random = new SplittableRandom(3L);
    private final RowTries tries = new RowTries();
    private final RowChanges changes = new RowChanges();
    private final TreeSet<Integer> loud = new TreeSet<>(); // by kind, which is the number of the entry
    private final TreeSet<Integer> changed = new TreeSet<>();

    @Test
    void everythingThatIsNotQuietIsDoneInOrder() {
        for (int round = 0; round < 20_000; ++round) {
            final int size = 1 + this.random.nextInt(100);
            this.tries.clear();
            this.changes.clear();
            this.loud.clear();
            this.changed.clear();
            final double entries = this.random.nextDouble() * 0.5;
            final double chance = this.random.nextDouble() * 0.3;
            for (int row = 0; row < size; ++row) {
                while (this.random.nextDouble() < entries) {
                    if (this.random.nextDouble() < chance) {
                        this.loud.add(this.tries.size);
                    }
                    this.tries.add(row, this.tries.size);
                    this.tries.answers[this.tries.size - 1] = (byte)(this.tries.size & 127); // tells the entries of a row apart
                }
            }

            final List<String> expected = new ArrayList<>();
            final List<String> done = new ArrayList<>();
            for (int row = 0; row < size; ++row) {
                final int from = row;
                row = this.changes.next(from, this.tries.nextLoud(from, size, this::isQuiet));
                for (int passed = from; passed < row; ++passed) {
                    this.expect(passed, expected);
                }
                if (row == size) {
                    break;
                }
                this.expect(row, expected);
                this.visit(row, done);
                // later rows may change at the turn of a row, or something quiet turns out to matter
                if (this.random.nextInt(3) == 0) {
                    final int other = this.random.nextInt(size);
                    this.changes.add(other);
                    if (other > row) {
                        this.changed.add(other);
                    }
                }
                if (this.random.nextInt(3) == 0 && this.tries.size != 0) {
                    final int other = this.random.nextInt(this.tries.size);
                    if (this.tries.rows[other] > row) {
                        this.loud.add(other);
                    }
                }
            }
            assertEquals(expected, done);
        }
    }

    private boolean isQuiet(final int row, final byte answer) {
        for (int i = 0; i < this.tries.size; ++i) {
            if (this.tries.rows[i] == row && this.tries.answers[i] == answer) {
                return !this.loud.contains(i);
            }
        }
        throw new AssertionError();
    }

    private void visit(final int row, final List<String> done) {
        final int first = this.tries.begin(row);
        if (this.changes.begin(row)) {
            done.add(row + " again");
            return;
        }
        for (int i = first; i < this.tries.size && this.tries.rows[i] == row; ++i) {
            if (!this.isQuiet(row, this.tries.answers[i])) {
                done.add(row + " " + i);
            }
        }
    }

    private void expect(final int row, final List<String> expected) {
        if (this.changed.contains(row)) {
            expected.add(row + " again");
            return;
        }
        for (int i = 0; i < this.tries.size; ++i) {
            if (this.tries.rows[i] == row && this.loud.contains(i)) {
                expected.add(row + " " + i);
            }
        }
    }
}
