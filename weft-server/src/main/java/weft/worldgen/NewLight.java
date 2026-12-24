package weft.worldgen;

import ca.spottedleaf.moonrise.patches.starlight.blockstate.StarlightAbstractBlockState;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.util.BitStorage;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import weft.Switch;

/**
 * Work that the light of a new chunk can do without. What is left out could not have changed a single level:
 * <ul>
 * <li>a block under the open sky does not spread its light to neighbours in the same chunk that are under the open sky as well,</li>
 * <li>the borders to the neighbour chunks need no check where it is dark on both sides and around,</li>
 * <li>a block that gives light does not spread it to neighbours that are as bright themselves, as in a lake of lava,</li>
 * <li>sources are looked for once per entry of a palette, not once per block.</li>
 * </ul>
 */
public final class NewLight {

    public static final Switch SWITCH = Switch.of("gen.light", true);

    private static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    // of an entry in the queue of the light engine
    private static final int LEVEL_BITS = 6 + 6 + 16;
    private static final int DIRECTIONS = LEVEL_BITS + 4;

    private NewLight() {
    }

    /**
     * The rows of a section, one bit per height, in which the two layers of blocks next to a border have no light.
     *
     * @param levels null is dark
     * @param alongX whether the border is crossed along x
     * @param last   whether it is the border at 15, not the one at 0
     */
    public static int darkRows(final byte[] levels, final boolean alongX, final boolean last) {
        if (levels == null) {
            return 0xFFFF;
        }
        int rows = 0;
        for (int y = 0; y < 16; ++y) {
            if (isDarkRow(levels, y, alongX, last)) {
                rows |= 1 << y;
            }
        }
        return rows;
    }

    /** One of {@link #darkRows}. */
    public static boolean isDarkRow(final byte[] levels, final int y, final boolean alongX, final boolean last) {
        if (levels == null) {
            return true;
        }
        final int row = y << 7; // half a byte per block, x first, then z: one word per line along x
        if (!alongX) {
            final int line = row + (last ? 14 << 3 : 0);
            return ((long) LONG.get(levels, line) | (long) LONG.get(levels, line + 8)) == 0L;
        }
        long any = 0L;
        for (int line = row; line < row + 128; line += 8) {
            any |= (long) LONG.get(levels, line);
        }
        return (last ? any >>> 56 : any & 0xFFL) == 0L;
    }

    /** Whether the palette of a section has blocks that give light. An entry that the main thread is adding just now may still be missing, on processors that reorder writes. */
    public static boolean mayShine(final LevelChunkSection section) {
        return section.maybeHas(state -> state == null || state.getLightEmission() != 0);
    }

    /** The heights, one bit each, at which a column of a section has no light. */
    public static int darkColumn(final byte[] levels, final int x, final int z) {
        if (levels == null) {
            return 0xFFFF;
        }
        int rows = 0;
        final int column = x | z << 4;
        for (int y = 0; y < 16; ++y) {
            final int index = column | y << 8;
            if ((levels[index >>> 1] >>> ((index & 1) << 2) & 15) == 0) {
                rows |= 1 << y;
            }
        }
        return rows;
    }

    /**
     * Leaves out the ways between blocks that all have full sky light already.
     *
     * @param lit        per column of the chunk, x + z * 16, the lowest block with full sky light
     * @param offsetX    what the queue adds to the coordinates
     * @return the new length of the queue
     */
    public static int thin(final long[] queue, final int from, final int to, final int[] lit, final int offsetX, final int offsetY, final int offsetZ) {
        int length = from;
        for (int i = from; i < to; ++i) {
            final long entry = queue[i];
            final int x = ((int) entry & 63) - offsetX & 15;
            final int z = ((int) entry >>> 6 & 63) - offsetZ & 15;
            final int y = ((int) entry >>> 12 & 0xFFFF) - offsetY;
            final int column = x | z << 4;
            // the order of the directions of the light engine: +x, -x, +z, -z, +y, -y
            int done = 0;
            if (x != 15 && y >= lit[column + 1]) {
                done |= 1;
            }
            if (x != 0 && y >= lit[column - 1]) {
                done |= 1 << 1;
            }
            if (z != 15 && y >= lit[column + 16]) {
                done |= 1 << 2;
            }
            if (z != 0 && y >= lit[column - 16]) {
                done |= 1 << 3;
            }
            if (y > lit[column]) {
                done |= 1 << 5;
            }
            final long left = entry & ~((long) done << DIRECTIONS);
            if ((left >>> DIRECTIONS & 63L) != 0L) {
                queue[length++] = left;
            }
        }
        return length;
    }

    /**
     * The blocks of a chunk that give light, in the order of their sections and places. A source does not spread to a neighbour in the same chunk that is
     * bright itself, so most of a lake of lava has nothing to do.
     */
    public static final class Sources {

        private static final int BRIGHT = 14; // no source reaches its neighbours with more

        /** Place in the section, number of the section from bit 12, level from bit 20, whether its shape matters in bit 24, directions left from bit 25. */
        public int[] found = new int[256];
        public int size;
        private int[] rows = {}; // of bright blocks along x, by z and height; one empty layer below and above

        public void find(final LevelChunkSection[] sections) {
            this.size = 0;
            int lowest = sections.length;
            for (int i = 0; i < sections.length; ++i) {
                final LevelChunkSection section = sections[i];
                if (!section.hasOnlyAir() && section.maybeHas(state -> state.getLightEmission() != 0)) {
                    lowest = Math.min(lowest, i);
                    this.find(section, i);
                }
            }
            if (this.size == 0) {
                return;
            }
            final int layers = sections.length * 16 + 2;
            if (this.rows.length < layers * 16) {
                this.rows = new int[layers * 16];
            }
            final int highest = this.found[this.size - 1] >>> 12 & 0xFF;
            for (int i = 0; i < this.size; ++i) {
                final int source = this.found[i];
                if ((source >>> 20 & 15) >= BRIGHT) {
                    this.rows[row(source)] |= 1 << (source & 15);
                }
            }
            for (int i = 0; i < this.size; ++i) {
                final int source = this.found[i];
                final int row = row(source);
                final int x = source & 15;
                final int z = source >>> 4 & 15;
                final int along = this.rows[row] << 1 >>> x; // bit 0 is the block at x - 1, bit 2 the one at x + 1
                // the order of the directions of the light engine: +x, -x, +z, -z, +y, -y
                final int done = along >>> 2 & 1
                    | (along & 1) << 1
                    | (z == 15 ? 0 : this.rows[row + 1] >>> x & 1) << 2
                    | (z == 0 ? 0 : this.rows[row - 1] >>> x & 1) << 3
                    | (this.rows[row + 16] >>> x & 1) << 4
                    | (this.rows[row - 16] >>> x & 1) << 5;
                this.found[i] = source | (~done & 63) << 25;
            }
            Arrays.fill(this.rows, lowest * 256, (highest + 1) * 256 + 32, 0);
        }

        private static int row(final int source) {
            return (source >>> 4 & 0xFFFF) + 16;
        }

        private static int kind(final BlockState state) {
            return state.getLightEmission() << 20 | (((StarlightAbstractBlockState) state).starlight$isConditionallyFullOpaque() ? 1 << 24 : 0);
        }

        private void find(final LevelChunkSection section, final int number) {
            if (this.found.length < this.size + 4096) {
                this.found = Arrays.copyOf(this.found, Math.max(this.found.length * 2, this.size + 4096));
            }
            final int[] found = this.found;
            int size = this.size;
            final BitStorage storage = section.states.data.storage();
            final Palette<BlockState> palette = section.states.data.palette();
            final int bits = storage.getBits();
            if (bits == 0 || bits > 8) {
                for (int index = 0; index < 4096; ++index) {
                    final BlockState state = section.states.get(index);
                    if (state.getLightEmission() != 0) {
                        found[size++] = index | number << 12 | kind(state);
                    }
                }
                this.size = size;
                return;
            }
            final int[] kinds = new int[1 << bits]; // 0 is dark
            for (int id = Math.min(palette.getSize(), kinds.length) - 1; id >= 0; --id) {
                final BlockState state = palette.valueFor(id);
                kinds[id] = state.getLightEmission() == 0 ? 0 : kind(state);
            }
            final long[] words = storage.getRaw();
            final int perWord = 64 / bits;
            final int mask = (1 << bits) - 1;
            long dark = 0L;
            boolean known = false;
            for (int i = 0, index = 0; index < 4096; ++i, index += perWord) {
                final long word = words[i];
                if (known && word == dark) {
                    continue;
                }
                final int before = size;
                long left = word;
                for (int j = 0, end = Math.min(perWord, 4096 - index); j < end; ++j, left >>>= bits) {
                    final int kind = kinds[(int) left & mask];
                    if (kind != 0) {
                        found[size++] = index + j | number << 12 | kind;
                    }
                }
                if (size == before) {
                    dark = word;
                    known = true;
                }
            }
            this.size = size;
        }
    }
}
