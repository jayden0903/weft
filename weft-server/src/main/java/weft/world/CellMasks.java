package weft.world;

import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.GlobalPalette;
import net.minecraft.world.level.chunk.Palette;
import weft.Switch;

/**
 * Facts about the blocks of one chunk section, one bit per cell of 4x4x4 blocks. {@code PalettedContainer.Data} keeps
 * them up to date, read them through {@code LevelChunkSection.weft$fluidCells()} and {@code weft$solidQuarts()}.
 *
 * @param fluidCells  a clear bit proves that no block of the cell holds a fluid
 * @param solidQuarts a set bit proves that all 64 blocks of the cell are {@code weft$alwaysConductor}
 */
public record CellMasks(long fluidCells, long solidQuarts) {

    /**
     * Writes only ever make the masks less precise. After this many writes that may have done so they are computed
     * again at the next query. A computation costs a few microseconds.
     */
    public static final int MAX_STALE_WRITES = 64;

    /** Computes the masks of a chunk on the thread that lights it. Without this the first query does it, on the main thread. */
    public static final Switch PRELOAD = Switch.of("maskpreload", true);

    private static final int FLUID = 1;
    private static final int NOT_CONDUCTOR = 2;

    /** The bit of the cell that holds a block. Coordinates are local to the section, 0..15. */
    public static long bit(final int x, final int y, final int z) {
        return 1L << ((x >> 2) | (z >> 2) << 2 | (y >> 2) << 4);
    }

    /** The same for an index into the block storage, {@code y << 8 | z << 4 | x}. */
    public static long bit(final int index) {
        return 1L << (((index >> 2) & 3) | ((index >> 6) & 3) << 2 | ((index >> 10) & 3) << 4);
    }

    /** The exact masks of the stored blocks. Nobody may write to the storage meanwhile. */
    public static CellMasks scan(final Palette<?> palette, final BitStorage storage) {
        byte[] kinds = null;
        if (!(palette instanceof GlobalPalette)) {
            kinds = new byte[palette.getSize()];
            int any = 0;
            int all = FLUID | NOT_CONDUCTOR;
            for (int id = 0; id < kinds.length; ++id) {
                kinds[id] = kind(palette.valueFor(id));
                any |= kinds[id];
                all &= kinds[id];
            }
            // The palette may list blocks that are gone, but never misses one. This is also the only exit for a palette with one entry.
            if (any == all) {
                return new CellMasks((any & FLUID) != 0 ? ~0L : 0L, (any & NOT_CONDUCTOR) != 0 ? 0L : ~0L);
            }
        }

        long fluid = 0L;
        long notSolid = 0L;
        final int bits = storage.getBits();
        final int size = storage.getSize();
        final long idMask = (1L << bits) - 1L;
        int index = 0;
        if (bits == 4 && size == 4096 && kinds != null) {
            // a word is a row of 16 blocks along x, and most rows are like the one before
            long last = ~storage.getRaw()[0];
            int row = 0; // for each of the four cells of the row: bit i for a fluid, bit 4 + i for one that is not solid
            for (long word : storage.getRaw()) {
                if (word != last) {
                    last = word;
                    row = 0;
                    for (int x = 0; x < 16; ++x, word >>>= 4) {
                        final int kind = kinds[(int)word & 15];
                        row |= ((kind & FLUID) | (kind & NOT_CONDUCTOR) << 3) << (x >> 2);
                    }
                }
                final int cells = ((index >> 6) & 3) << 2 | ((index >> 10) & 3) << 4;
                fluid |= (row & 15L) << cells;
                notSolid |= (row >> 4 & 15L) << cells;
                index += 16;
            }
            return new CellMasks(fluid, ~notSolid);
        }
        // reads the words of SimpleBitStorage in order, which is almost twice as fast as storage.get(index)
        for (long word : storage.getRaw()) {
            for (int left = 64 / bits; left > 0 && index < size; --left, ++index, word >>>= bits) {
                final int id = (int)(word & idMask);
                final int kind = kinds != null ? kinds[id] : kind(palette.valueFor(id));
                if ((kind & FLUID) != 0) {
                    fluid |= bit(index);
                }
                if ((kind & NOT_CONDUCTOR) != 0) {
                    notSolid |= bit(index);
                }
            }
        }
        return new CellMasks(fluid, ~notSolid);
    }

    private static byte kind(final Object state) {
        final BlockState block = (BlockState)state;
        return (byte)((block.getFluidState().isEmpty() ? 0 : FLUID) | (block.weft$alwaysConductor ? 0 : NOT_CONDUCTOR));
    }
}
