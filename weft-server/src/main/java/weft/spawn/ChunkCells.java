package weft.spawn;

import java.util.Arrays;

/**
 * A table from chunk positions to one number each, 0 for all others. {@link #clear()} takes no time, and chunks that are side by
 * side in the world are mostly side by side in memory, so walking over a square of chunks is cheap.
 */
final class ChunkCells {

    // key: generation, chunk z, chunk x; a cell with the key of an older generation is free
    private static final int COORDINATE_BITS = 22; // the world ends at chunk 1,875,000, and SectionPos.asLong has as many
    private static final long COORDINATE_MASK = (1L << COORDINATE_BITS) - 1L;
    private static final int GENERATION_SHIFT = 2 * COORDINATE_BITS;
    private static final long LAST_GENERATION = (1L << (Long.SIZE - GENERATION_SHIFT)) - 1L;
    /** From a cell that is taken to the next one to try. Odd, so this visits all of them. Neighbours stay neighbours. */
    private static final int STEP = 0x6A35;

    private int sideBits = 4; // small, because every level has tables, and most levels of some servers have no players
    private long[] cells = new long[2 << 2 * this.sideBits]; // key, value, key, value, ...
    private int[] used = new int[1 << 2 * this.sideBits - 1]; // the table is never more than half full
    private int size;
    private long generation = 1L;

    void clear() {
        this.size = 0;
        if (++this.generation > LAST_GENERATION) {
            Arrays.fill(this.cells, 0L);
            this.generation = 1L;
        }
    }

    long get(final int chunkX, final int chunkZ) {
        final long key = this.key(chunkX, chunkZ);
        for (int cell = this.firstCell(chunkX, chunkZ); ; cell = this.nextCell(cell)) {
            final long found = this.cells[2 * cell];
            if (found == key) {
                return this.cells[2 * cell + 1];
            }
            if (found >>> GENERATION_SHIFT != this.generation) {
                return 0L;
            }
        }
    }

    /** The cell of the chunk, a new one with the value 0 if it has none. Only valid until the next call. */
    int cell(final int chunkX, final int chunkZ) {
        final long key = this.key(chunkX, chunkZ);
        int cell = this.firstCell(chunkX, chunkZ);
        while (this.cells[2 * cell] != key) {
            if (this.cells[2 * cell] >>> GENERATION_SHIFT != this.generation) {
                if (this.size == this.used.length) {
                    this.grow();
                    return this.cell(chunkX, chunkZ);
                }
                this.used[this.size++] = cell;
                this.cells[2 * cell] = key;
                this.cells[2 * cell + 1] = 0L;
                break;
            }
            cell = this.nextCell(cell);
        }
        return cell;
    }

    long value(final int cell) {
        return this.cells[2 * cell + 1];
    }

    void set(final int cell, final long value) {
        this.cells[2 * cell + 1] = value;
    }

    /** The number of chunks that have a cell. */
    int size() {
        return this.size;
    }

    /** The cell of the chunk that got the index-th one. */
    int usedCell(final int index) {
        return this.used[index];
    }

    int chunkX(final int cell) {
        return (int)(this.cells[2 * cell] << (Long.SIZE - COORDINATE_BITS) >> (Long.SIZE - COORDINATE_BITS));
    }

    int chunkZ(final int cell) {
        return (int)(this.cells[2 * cell] << (Long.SIZE - GENERATION_SHIFT) >> (Long.SIZE - COORDINATE_BITS));
    }

    private long key(final int chunkX, final int chunkZ) {
        return this.generation << GENERATION_SHIFT | (chunkZ & COORDINATE_MASK) << COORDINATE_BITS | (chunkX & COORDINATE_MASK);
    }

    private int firstCell(final int chunkX, final int chunkZ) {
        final int mask = (1 << this.sideBits) - 1;
        return (chunkZ & mask) << this.sideBits | (chunkX & mask);
    }

    private int nextCell(final int cell) {
        return cell + STEP & (1 << 2 * this.sideBits) - 1;
    }

    private void grow() {
        final long[] oldCells = this.cells;
        final int[] oldUsed = this.used;
        ++this.sideBits;
        this.cells = new long[2 << 2 * this.sideBits];
        this.used = new int[1 << 2 * this.sideBits - 1];
        this.size = 0;
        for (final int old : oldUsed) {
            final int chunkX = (int)(oldCells[2 * old] << (Long.SIZE - COORDINATE_BITS) >> (Long.SIZE - COORDINATE_BITS));
            final int chunkZ = (int)(oldCells[2 * old] << (Long.SIZE - GENERATION_SHIFT) >> (Long.SIZE - COORDINATE_BITS));
            this.set(this.cell(chunkX, chunkZ), oldCells[2 * old + 1]);
        }
    }
}
