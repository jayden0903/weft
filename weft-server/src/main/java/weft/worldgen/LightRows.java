package weft.worldgen;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;
import net.minecraft.core.Direction;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.Palette;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.phys.shapes.Shapes;

/**
 * The light of one chunk by whole rows of blocks. The level of a block is the most that any way from a source leaves over, in whatever order the ways are gone. So level 14 is
 * "next to a 15, and light gets in", level 13 is "next to a 14, light gets in, and not lit yet", and so on: 15 rounds over bits, 64 blocks at a time, instead of a queue of
 * single blocks. This class knows the blocks of the chunk and what comes in at its borders; {@link NewChunkLight} knows the neighbours and Starlight.
 *
 * <p>Sections are counted from the lowest one that has light, which is one below the world, to one above it. Four rows along x make a word, four words a layer: block x, z, y of
 * section s is bit {@code x + 16 * (z & 3)} of word {@code 4 + (s << 6) + (y << 2) + (z >> 2)}. The first and the last layer of the arrays belong to no section.</p>
 *
 * <p>Work is done for a section only when light gets there: what its blocks are is not even read before.</p>
 */
public final class LightRows {

    // the directions in the order of Starlight
    static final int EAST = 0, WEST = 1, SOUTH = 2, NORTH = 3, UP = 4, DOWN = 5;
    private static final Direction[] MOVES = {Direction.EAST, Direction.WEST, Direction.SOUTH, Direction.NORTH, Direction.UP, Direction.DOWN};

    /** More sections do not fit into a mask. Such a world is lit by Starlight. */
    static final int MOST_SECTIONS = 64;

    static final VarHandle LONG = MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    private static final long NOT_WEST = 0xFFFEFFFEFFFEFFFEL; // x > 0
    private static final long NOT_EAST = 0x7FFF7FFF7FFF7FFFL; // x < 15

    // what light does at a block state, see BlockStateBase.weft$light
    private static final int KNOWN = 1, OPEN = 2, CLEAR = 4, SHAPED = 8, ODD = 16;
    private static final int EMISSION = 8, OPACITY = 12, FULL = 16, PART = 22;

    private int sections;
    private LevelChunkSection[] blocks;
    /** The highest section that is not empty, -1 for an empty chunk. */
    private int highest;

    // which sections: nothing but air; no way in for light; blocks read into the rows; with blocks that have a shape; with opacities from 2 to 14; with sources
    private long air, shut, read, shaped, odd, shining;
    /** The sections that light may enter in this run. */
    private long usable;
    /** The sections in which everything has full light. */
    private long bright;
    /** The sections with anything in {@link #seen} and the levels. */
    private long touched;

    private long[] open, clear;
    private long[] seen, front, next;
    private final long[][] level = new long[4][]; // the levels of the blocks, one bit of the number each
    private final long[][] full = new long[6][]; // a face that light does not pass
    private final long[][] part = new long[6][]; // a face that hides a part of the next block
    private final long[][] pair = new long[6][]; // two such parts that hide everything between them, at the block that is entered
    private final long[][] odds = new long[15][]; // blocks that take 2 to 14 levels
    private int oddLevels;

    // blocks that light comes from in later rounds
    private final int[][] laterWords = new int[16][16];
    private final long[][] laterBits = new long[16][16];
    private final int[] laterCount = new int[16];
    private int laterLevels;

    // the front: sections with blocks in it, and the sections above and below its outermost layers
    private long active, above, below;

    private final int[] flags = new int[256];
    private final int[] ids = new int[256];
    private final long[] found = new long[65]; // the last one stays empty
    private final long[] unequal = new long[512];

    // ---- block states

    private static int flags(final BlockState state) {
        final int flags = state.weft$light;
        return flags != 0 ? flags : (state.weft$light = describe(state));
    }

    private static int describe(final BlockState state) {
        final int opacity = Math.min(15, Math.max(0, state.getLightBlock()));
        int flags = KNOWN | opacity << OPACITY | (state.getLightEmission() & 15) << EMISSION;
        flags |= opacity == 0 ? OPEN | CLEAR : opacity == 1 ? OPEN : opacity < 15 ? ODD : 0;
        if (state.starlight$isConditionallyFullOpaque()) {
            flags |= SHAPED;
            for (int d = 0; d < 6; ++d) {
                final var face = state.getFaceOcclusionShape(MOVES[d]);
                if (Shapes.faceShapeOccludes(Shapes.empty(), face)) {
                    flags |= 1 << FULL + d;
                } else if (!face.isEmpty()) {
                    flags |= 1 << PART + d;
                }
            }
        }
        return flags;
    }

    static boolean isShaped(final BlockState state) {
        return (flags(state) & SHAPED) != 0;
    }

    static boolean isOpen(final BlockState state) {
        return (flags(state) & 15 << OPACITY) != 15 << OPACITY;
    }

    static int opacity(final BlockState state) {
        return Math.max(1, flags(state) >>> OPACITY & 15);
    }

    /** Whether light that moves this way gets from one block into the next, as far as their shapes say. */
    static boolean passes(final BlockState from, final BlockState into, final int d) {
        final int a = flags(from);
        final int b = flags(into);
        if ((a >>> FULL + d & 1) != 0 || (b >>> FULL + (d ^ 1) & 1) != 0) {
            return false;
        }
        return (a >>> PART + d & 1) == 0 || (b >>> PART + (d ^ 1) & 1) == 0
            || !Shapes.faceShapeOccludes(from.getFaceOcclusionShape(MOVES[d]), into.getFaceOcclusionShape(MOVES[d ^ 1]));
    }

    /** Whether the palette of a section has such blocks. They need not be there any more. */
    static boolean mayBeShaped(final LevelChunkSection section) {
        // the main thread may be putting blocks into a chunk around: not every processor shows a new entry before the number of entries
        return section != null && !section.hasOnlyAir() && section.maybeHas(state -> state == null || isShaped(state));
    }

    // ---- the blocks of a chunk

    private void size(final int count) {
        this.sections = count;
        final int words = (count << 6) + 8;
        if (this.open != null && this.open.length >= words) {
            return; // a thread lights chunks of all worlds
        }
        this.open = new long[words];
        this.clear = new long[words];
        this.seen = new long[words];
        this.front = new long[words];
        this.next = new long[words];
        for (int i = 0; i < 4; ++i) {
            this.level[i] = new long[words];
        }
        for (int d = 0; d < 6; ++d) {
            this.full[d] = new long[words];
            this.part[d] = new long[words];
            this.pair[d] = new long[words];
        }
        Arrays.fill(this.odds, null);
    }

    /**
     * Has to be called first. The blocks may not change until {@link #forget}.
     *
     * @param chunkSections the sections with blocks, without the one below and the one above
     */
    boolean blocks(final LevelChunkSection[] chunkSections) {
        final int count = chunkSections.length + 2;
        if (count > MOST_SECTIONS) {
            return false;
        }
        if (this.blocks != null) {
            this.forget(); // the last chunk has failed
        }
        this.size(count);
        this.blocks = chunkSections;
        this.highest = -1;
        this.air = 1L | 1L << count - 1;
        this.shut = this.read = this.shaped = this.odd = this.shining = 0L;
        for (int s = count - 2; s > 0; --s) {
            final long bit = 1L << s;
            final LevelChunkSection section = chunkSections[s - 1];
            if (section == null || section.hasOnlyAir()) {
                this.air |= bit;
                continue;
            }
            this.highest = Math.max(this.highest, s);
            final PalettedContainer.Data<BlockState> data = data(section);
            if (data == null) {
                this.readOneByOne(s, section);
                continue;
            }
            final Palette<BlockState> palette = data.palette();
            int any = 0;
            for (int id = palette.getSize() - 1; id >= 0; --id) {
                any |= flags(palette.valueFor(id));
            }
            if ((any & 15 << EMISSION) != 0) {
                this.shining |= bit;
            }
            if ((any & (OPEN | ODD)) == 0) {
                this.shut |= bit;
            }
        }
        return true;
    }

    /** Null if the ids of this section are not those of a small palette. */
    private static PalettedContainer.Data<BlockState> data(final LevelChunkSection section) {
        if (!section.weft$plain) {
            return null;
        }
        final PalettedContainer.Data<BlockState> data = section.states.data;
        final int bits = data.storage().getBits();
        return bits == 0 || bits >= 4 && bits <= 8 ? data : null;
    }

    void forget() {
        this.clean();
        for (long left = this.shaped; left != 0L; left &= left - 1L) {
            final int at = 4 + (Long.numberOfTrailingZeros(left) << 6);
            for (int d = 0; d < 6; ++d) {
                Arrays.fill(this.full[d], at, at + 64, 0L);
                Arrays.fill(this.part[d], at, at + 64, 0L);
                Arrays.fill(this.pair[d], at, at + 64, 0L);
            }
        }
        for (long left = this.odd; left != 0L; left &= left - 1L) {
            final int at = 4 + (Long.numberOfTrailingZeros(left) << 6);
            for (int opacities = this.oddLevels; opacities != 0; opacities &= opacities - 1) {
                Arrays.fill(this.odds[Integer.numberOfTrailingZeros(opacities)], at, at + 64, 0L);
            }
        }
        this.oddLevels = 0;
        this.shaped = this.odd = this.read = 0L;
        this.blocks = null;
    }

    int highest() {
        return this.highest;
    }

    private void read(final int s) {
        final long bit = 1L << s;
        if ((this.read & bit) != 0L) {
            return;
        }
        this.read |= bit;
        final int at = 4 + (s << 6);
        if (((this.air | this.shut) & bit) != 0L) {
            final long all = (this.air & bit) != 0L ? -1L : 0L;
            Arrays.fill(this.open, at, at + 64, all);
            Arrays.fill(this.clear, at, at + 64, all);
            if (all != 0L) {
                return;
            }
        }
        final PalettedContainer.Data<BlockState> data = data(this.blocks[s - 1]);
        final Palette<BlockState> palette = data.palette();
        final int size = palette.getSize();
        final int[] of = this.flags;
        int clear = 0;
        int veiled = 0; // takes one level
        int any = 0;
        for (int id = 0; id < size; ++id) {
            final int f = flags(palette.valueFor(id));
            of[id] = f;
            any |= f;
            clear += f >>> 2 & 1;
            veiled += (f & (OPEN | CLEAR)) == OPEN ? 1 : 0;
        }
        final int bits = data.storage().getBits();
        final long[] raw = data.storage().getRaw();
        if ((this.shut & bit) == 0L) {
            if (bits == 0) {
                Arrays.fill(this.open, at, at + 64, (any & OPEN) != 0 ? -1L : 0L);
                Arrays.fill(this.clear, at, at + 64, (any & CLEAR) != 0 ? -1L : 0L);
            } else {
                // the blocks are clear, veiled or closed: two of the three are enough
                final int closed = size - clear - veiled;
                final boolean byOpen = clear + veiled <= closed + Math.min(clear, veiled);
                Arrays.fill(this.clear, at, at + 64, 0L);
                Arrays.fill(this.open, at, at + 64, 0L);
                if (byOpen || clear <= veiled) {
                    this.collect(raw, bits, of, size, OPEN | CLEAR, OPEN | CLEAR, this.clear, at);
                }
                if (byOpen || veiled < clear) {
                    this.collect(raw, bits, of, size, OPEN | CLEAR, OPEN, this.open, at);
                }
                if (byOpen) {
                    or(this.open, this.clear, at);
                } else {
                    this.collect(raw, bits, of, size, OPEN, 0, this.found(), 0);
                    if (clear <= veiled) {
                        for (int i = 0; i < 64; ++i) {
                            this.open[at + i] = ~this.found[i];
                        }
                    } else {
                        for (int i = 0; i < 64; ++i) {
                            final long all = ~this.found[i];
                            this.clear[at + i] = all & ~this.open[at + i];
                            this.open[at + i] = all;
                        }
                    }
                }
            }
        }
        if ((any & ODD) != 0) {
            this.odd |= bit;
            for (int opacity = 2; opacity < 15; ++opacity) {
                if (this.collect(raw, bits, of, size, 15 << OPACITY, opacity << OPACITY, this.found(), 0)) {
                    or(this.odds(opacity), at, this.found);
                }
            }
        }
        if ((any & SHAPED) != 0) {
            this.shaped |= bit;
            for (int id = 0; id < size; ++id) {
                if ((of[id] & SHAPED) != 0 && of[id] >>> FULL != 0) {
                    this.ids[0] = id;
                    if (this.match(raw, bits, 1, this.found(), 0)) {
                        this.faces(of[id], at);
                    }
                }
            }
            this.pairs(s);
        }
    }

    private void faces(final int f, final int at) {
        for (int d = 0; d < 6; ++d) {
            if ((f >>> FULL + d & 1) != 0) {
                or(this.full[d], at, this.found);
            }
            if ((f >>> PART + d & 1) != 0) {
                or(this.part[d], at, this.found);
            }
        }
    }

    private long[] found() {
        Arrays.fill(this.found, 0L);
        return this.found;
    }

    private long[] odds(final int opacity) {
        this.oddLevels |= 1 << opacity;
        long[] rows = this.odds[opacity];
        if (rows == null) {
            rows = this.odds[opacity] = new long[this.open.length];
        }
        return rows;
    }

    private static void or(final long[] into, final long[] rows, final int at) {
        for (int w = at, end = at + 64; w < end; ++w) {
            into[w] |= rows[w];
        }
    }

    private static void or(final long[] into, final int at, final long[] rows) {
        for (int i = 0; i < 64; ++i) {
            into[at + i] |= rows[i];
        }
    }

    /** A section whose palette is no small list: a plugin's own container, or more than 256 kinds of blocks. */
    private void readOneByOne(final int s, final LevelChunkSection section) {
        final long bit = 1L << s;
        final int at = 4 + (s << 6);
        this.read |= bit;
        int any = 0;
        for (int w = 0; w < 64; ++w) {
            long open = 0L;
            long clear = 0L;
            for (int i = 0; i < 64; ++i) {
                final int f = flags(section.getBlockState(i & 15, w >> 2, (w & 3) << 2 | i >> 4));
                any |= f;
                open |= (long) (f >>> 1 & 1) << i;
                clear |= (long) (f >>> 2 & 1) << i;
                if ((f & ODD) != 0) {
                    this.odds(f >>> OPACITY & 15)[at + w] |= 1L << i;
                }
                if (f >>> FULL != 0) {
                    for (int d = 0; d < 6; ++d) {
                        this.full[d][at + w] |= (long) (f >>> FULL + d & 1) << i;
                        this.part[d][at + w] |= (long) (f >>> PART + d & 1) << i;
                    }
                }
            }
            this.open[at + w] = open;
            this.clear[at + w] = clear;
        }
        this.shining |= (any & 15 << EMISSION) != 0 ? bit : 0L;
        this.odd |= (any & ODD) != 0 ? bit : 0L;
        if ((any & SHAPED) != 0) {
            this.shaped |= bit;
            this.pairs(s);
        }
    }

    private BlockState state(final int word, final int bit) {
        final int s = word - 4 >> 6;
        if ((this.air >>> s & 1L) != 0L) {
            return Blocks.AIR.defaultBlockState();
        }
        return this.blocks[s - 1].getBlockState(bit & 15, word - 4 >> 2 & 15, (word & 3) << 2 | bit >> 4);
    }

    /** Looks for blocks that hide a part of each other's side. The section has just been read, those above and below may have been. */
    private void pairs(final int s) {
        final int at = 4 + (s << 6);
        for (int d = 0; d < 6; ++d) {
            // what is entered: this section, and the layer next to it that light from this section enters
            this.pairs(d, Math.max(4, d == DOWN ? at - 4 : at), Math.min(this.open.length - 4, d == UP ? at + 68 : at + 64));
        }
    }

    private void pairs(final int d, final int intoFrom, final int intoTo) {
        final long[] out = this.part[d];
        final long[] in = this.part[d ^ 1];
        for (int w = intoFrom; w < intoTo; ++w) {
            if (in[w] == 0L) {
                continue;
            }
            for (long left = in[w] & moved(out, w, d); left != 0L; left &= left - 1L) {
                final int bit = Long.numberOfTrailingZeros(left);
                final int x = (bit & 15) - (d == EAST ? 1 : d == WEST ? -1 : 0);
                final int row = (w << 2 | bit >> 4) - (d == SOUTH ? 1 : d == NORTH ? -1 : d == UP ? 16 : d == DOWN ? -16 : 0);
                final BlockState from = this.state(row >> 2, (row & 3) << 4 | x);
                if (Shapes.faceShapeOccludes(from.getFaceOcclusionShape(MOVES[d]), this.state(w, bit).getFaceOcclusionShape(MOVES[d ^ 1]))) {
                    this.pair[d][w] |= 1L << bit;
                }
            }
        }
    }

    /** The rows of a word after everything has moved one block. */
    private static long moved(final long[] rows, final int w, final int d) {
        return switch (d) {
            case EAST -> rows[w] << 1 & NOT_WEST;
            case WEST -> rows[w] >>> 1 & NOT_EAST;
            case SOUTH -> rows[w] << 16 | ((w & 3) == 0 ? 0L : rows[w - 1] >>> 48);
            case NORTH -> rows[w] >>> 16 | ((w & 3) == 3 ? 0L : rows[w + 1] << 48);
            case UP -> rows[w - 4];
            default -> rows[w + 4];
        };
    }

    // ---- finding ids in the storage of a section

    private static final long[] LOW = new long[9]; // of a number of bits: all bits of an id but the highest one
    private static final long[] HIGH = new long[9]; // the highest one
    private static final long[][] FOLD = new long[9][4];
    static {
        for (int bits = 4; bits <= 8; ++bits) {
            for (int i = 0, count = 64 / bits; i < count; ++i) {
                HIGH[bits] |= 1L << i * bits + bits - 1;
                // after a step, 2, 4, 8, 16 neighbouring results lie together at the place of the first of them
                for (int step = 0; step < 4; ++step) {
                    final int together = 2 << step;
                    FOLD[bits][step] |= 1L << i / together * together * bits + i % together;
                }
            }
            LOW[bits] = ((1L << bits - 1) - 1L) * (HIGH[bits] >>> bits - 1);
        }
    }

    private boolean collect(final long[] raw, final int bits, final int[] of, final int size, final int mask, final int value, final long[] into, final int at) {
        int count = 0;
        for (int id = 0; id < size; ++id) {
            if ((of[id] & mask) == value) {
                this.ids[count++] = id;
            }
        }
        return count != 0 && this.match(raw, bits, count, into, at);
    }

    /** Sets the bits of all blocks with one of the first ids in {@link #ids}. */
    private boolean match(final long[] raw, final int bits, final int count, final long[] into, final int at) {
        if (bits == 0) {
            Arrays.fill(into, at, at + 64, -1L); // there is only one id
            return true;
        }
        final long low = LOW[bits];
        final long high = HIGH[bits];
        final long one = high >>> bits - 1;
        final long[] unequal = this.unequal;
        final int words = raw.length;
        for (int i = 0; i < count; i += 4) {
            compare(raw, unequal, words, low, this.ids[i] * one, this.ids[Math.min(i + 1, count - 1)] * one, this.ids[Math.min(i + 2, count - 1)] * one,
                this.ids[Math.min(i + 3, count - 1)] * one, i == 0 ? -1L : 0L);
        }
        final int per = 64 / bits;
        final long[] fold = FOLD[bits];
        final long fold0 = fold[0], fold1 = fold[1], fold2 = fold[2], fold3 = fold[3];
        final int shift = bits - 1;
        // the last word may be longer than the section
        final long last = 4096 - (words - 1) * per >= per ? high : high & (1L << (4096 - (words - 1) * per) * bits) - 1L;
        boolean any = false;
        for (int i = 0; i < words; ++i) {
            long t = ~unequal[i] & (i == words - 1 ? last : high);
            if (t == 0L) {
                continue;
            }
            any = true;
            if (t == high) {
                t = (1L << per) - 1L;
            } else {
                t >>>= shift;
                t = (t | t >>> shift) & fold0;
                t = (t | t >>> 2 * shift) & fold1;
                t = (t | t >>> 4 * shift) & fold2;
                t = per <= 8 ? t : (t | t >>> 8 * shift) & fold3;
            }
            final int block = i * per;
            into[at + (block >> 6)] |= t << block;
            if ((block & 63) + per > 64) {
                into[at + (block >> 6) + 1] |= t >>> 64 - (block & 63);
            }
        }
        return any;
    }

    /** The highest bit of a field stays set if the id in it is none of these. Every id of a section is a field, so a loop over whole words. */
    private static void compare(final long[] raw, final long[] unequal, final int words, final long low, final long a, final long b, final long c, final long d, final long first) {
        for (int i = 0; i < words; ++i) {
            final long word = raw[i];
            final long wa = word ^ a, wb = word ^ b, wc = word ^ c, wd = word ^ d;
            unequal[i] = (unequal[i] | first) & ((wa & low) + low | wa) & ((wb & low) + low | wb) & ((wc & low) + low | wc) & ((wd & low) + low | wd);
        }
    }

    // ---- one kind of light

    private void clean() {
        for (long left = this.touched; left != 0L; left &= left - 1L) {
            final int at = 4 + (Long.numberOfTrailingZeros(left) << 6);
            Arrays.fill(this.seen, at, at + 64, 0L);
            for (final long[] rows : this.level) {
                Arrays.fill(rows, at, at + 64, 0L);
            }
        }
        this.touched = 0L;
        this.bright = 0L;
        for (int levels = this.laterLevels; levels != 0; levels &= levels - 1) {
            this.laterCount[Integer.numberOfTrailingZeros(levels)] = 0;
        }
        this.laterLevels = 0;
        this.active = this.above = this.below = 0L;
    }

    private void later(final int level, final int word, final long bits) {
        final int count = this.laterCount[level]++;
        if (count == this.laterWords[level].length) {
            this.laterWords[level] = Arrays.copyOf(this.laterWords[level], count * 2);
            this.laterBits[level] = Arrays.copyOf(this.laterBits[level], count * 2);
        }
        this.laterWords[level][count] = word;
        this.laterBits[level][count] = bits;
        this.laterLevels |= 1 << level;
    }

    /** Starts with the blocks of the chunk that give light. */
    void sources() {
        this.clean();
        this.usable = -1L >>> 64 - this.sections;
        for (long left = this.shining; left != 0L; left &= left - 1L) {
            final int s = Long.numberOfTrailingZeros(left);
            final int at = 4 + (s << 6);
            final LevelChunkSection section = this.blocks[s - 1];
            final PalettedContainer.Data<BlockState> data = data(section);
            if (data == null) {
                for (int i = 0; i < 4096; ++i) {
                    final int emission = flags(section.getBlockState(i & 15, i >> 8, i >> 4 & 15)) >>> EMISSION & 15;
                    if (emission != 0) {
                        this.later(emission, at + (i >> 6), 1L << i);
                    }
                }
                continue;
            }
            final Palette<BlockState> palette = data.palette();
            final int size = palette.getSize();
            int levels = 0;
            int any = 0;
            for (int id = 0; id < size; ++id) {
                this.flags[id] = flags(palette.valueFor(id));
                any |= this.flags[id];
                levels |= 1 << (this.flags[id] >>> EMISSION & 15);
            }
            if ((any & SHAPED) != 0 && (this.read >>> s & 1L) == 0L) {
                this.read(s); // the round after this one asks for the faces, also where no light gets in
                for (int id = 0; id < size; ++id) {
                    this.flags[id] = flags(palette.valueFor(id));
                }
            }
            for (levels &= ~1; levels != 0; levels &= levels - 1) {
                final int emission = Integer.numberOfTrailingZeros(levels);
                if (this.collect(data.storage().getRaw(), data.storage().getBits(), this.flags, size, 15 << EMISSION, emission << EMISSION, this.found(), 0)) {
                    for (int i = 0; i < 64; ++i) {
                        if (this.found[i] != 0L) {
                            this.later(emission, at + i, this.found[i]);
                        }
                    }
                }
            }
        }
    }

    /**
     * Starts with the sky. Full light falls until a block takes something of it, through sections that light cannot spread in as well.
     *
     * @return the lowest section that any of it gets into, at least from above
     */
    int sky() {
        this.clean();
        this.top = -1;
        int entered = this.highest;
        this.bright = this.highest < 0 ? -1L : ~((2L << this.highest) - 1L);
        long a = -1L, b = -1L, c = -1L, d = -1L;
        boolean all = true;
        final long[] seen = this.seen;
        for (int s = this.highest; s >= 0; --s) {
            entered = s;
            final long bit = 1L << s;
            final int at = 4 + (s << 6);
            if ((this.air & bit) != 0L) {
                if ((this.shaped >>> 1 & bit) != 0L) { // the blocks above may keep it to themselves
                    final long[] out = this.full[DOWN];
                    a &= ~out[at + 64];
                    b &= ~out[at + 65];
                    c &= ~out[at + 66];
                    d &= ~out[at + 67];
                    if (all && (a & b & c & d) != -1L) {
                        all = false;
                        this.edge(at + 60, s);
                    }
                    if ((a | b | c | d) == 0L) {
                        break;
                    }
                }
                if (all) {
                    this.bright |= bit;
                    continue;
                }
                this.touched |= bit;
                for (int w = at; w < at + 64; w += 4) {
                    seen[w] = a;
                    seen[w + 1] = b;
                    seen[w + 2] = c;
                    seen[w + 3] = d;
                }
                continue;
            }
            if ((this.shut & bit) != 0L) {
                if (all) {
                    this.edge(at + 60, s);
                }
                break; // nothing in it is clear
            }
            this.read(s);
            final long[] clear = this.clear;
            final boolean shapes = ((this.shaped | this.shaped >>> 1) & bit) != 0L;
            final long[] out = this.full[DOWN], in = this.full[UP], pair = this.pair[DOWN];
            int w = at + 60;
            for (; w >= at; w -= 4) {
                a &= clear[w];
                b &= clear[w + 1];
                c &= clear[w + 2];
                d &= clear[w + 3];
                if (shapes) {
                    a &= ~(out[w + 4] | in[w] | pair[w]);
                    b &= ~(out[w + 5] | in[w + 1] | pair[w + 1]);
                    c &= ~(out[w + 6] | in[w + 2] | pair[w + 2]);
                    d &= ~(out[w + 7] | in[w + 3] | pair[w + 3]);
                }
                if (all && (a & b & c & d) != -1L) {
                    all = false;
                    this.edge(w, s);
                }
                seen[w] = a;
                seen[w + 1] = b;
                seen[w + 2] = c;
                seen[w + 3] = d;
                if ((a | b | c | d) == 0L) {
                    break;
                }
            }
            if (all) {
                this.bright |= bit;
                Arrays.fill(seen, at, at + 64, 0L);
                continue;
            }
            this.touched |= bit;
            if (w >= at) {
                break;
            }
        }
        return Math.max(entered, 0);
    }

    /** The first word of the highest layer that is not in full light, -1 if there is none. */
    private int top = -1;

    private void edge(final int word, final int s) {
        this.top = word;
        this.touched |= 1L << s;
    }

    /**
     * The sections that light may spread in. Only for light of the sky, after {@link #sky}: the others have no light of their own.
     */
    void only(final long sections) {
        this.usable = sections & -1L >>> 64 - this.sections;
        for (long left = this.touched & ~this.usable; left != 0L; left &= left - 1L) {
            final int at = 4 + (Long.numberOfTrailingZeros(left) << 6);
            Arrays.fill(this.seen, at, at + 64, 0L);
        }
        this.touched &= this.usable;
        this.bright &= this.usable;
        for (long left = this.touched; left != 0L; left &= left - 1L) {
            final int s = Long.numberOfTrailingZeros(left);
            final int at = 4 + (s << 6);
            for (final long[] rows : this.level) {
                System.arraycopy(this.seen, at, rows, at, 64);
            }
        }
        if (this.top < 0) {
            return;
        }
        // light spreads from the layer above the first one with a shadow on
        for (long left = this.touched; left != 0L; left &= left - 1L) {
            final int s = Long.numberOfTrailingZeros(left);
            final int at = 4 + (s << 6);
            final int to = Math.min(at + 64, this.top + 8);
            if (at < to) {
                System.arraycopy(this.seen, at, this.front, at, to - at);
                this.advance(this.front, s);
            }
        }
        if ((this.top & 63) == 0) {
            final int s = this.top >> 6; // the section above
            if ((this.bright >>> s & 1L) != 0L) {
                Arrays.fill(this.front, this.top + 4, this.top + 8, -1L);
                this.active |= 1L << s;
                this.below |= 1L << s - 1;
            }
        }
    }

    private boolean advance(final long[] rows, final int s) {
        final int at = 4 + (s << 6);
        long any = 0L;
        for (int w = at, end = at + 64; w < end; ++w) {
            any |= rows[w];
        }
        if (any == 0L) {
            return false;
        }
        this.active |= 1L << s;
        if ((rows[at] | rows[at + 1] | rows[at + 2] | rows[at + 3]) != 0L) {
            this.below |= 1L << s >>> 1;
        }
        if ((rows[at + 60] | rows[at + 61] | rows[at + 62] | rows[at + 63]) != 0L) {
            this.above |= 1L << s << 1;
        }
        return true;
    }

    // ---- light from outside

    /** Whether anything in this section could get light. */
    boolean takes(final int s) {
        return ((this.usable & ~this.bright & ~this.shut) >>> s & 1L) != 0L;
    }

    /**
     * The blocks at a border of the chunk that light can get into and that have none yet, 16 bits along the border.
     *
     * @param d where the light goes to: at 15 if that is west or north
     */
    int waiting(final int s, final int y, final int d) {
        this.read(s);
        final int w = 4 + (s << 6) + (y << 2);
        final long[] in = this.full[d ^ 1];
        final boolean odd = (this.odd >>> s & 1L) != 0L;
        if (d >= 2) {
            final int at = d == SOUTH ? w : w + 3;
            final long rows = (this.open[at] | (odd ? this.oddRows(at) : 0L)) & ~this.seen[at] & ~in[at];
            return (int) (d == SOUTH ? rows : rows >>> 48) & 0xFFFF;
        }
        int out = 0;
        final int shift = d == EAST ? 0 : 15;
        for (int i = 0; i < 4; ++i) {
            final long rows = (this.open[w + i] | (odd ? this.oddRows(w + i) : 0L)) & ~this.seen[w + i] & ~in[w + i];
            out |= (int) ((rows >>> shift & 0x0001000100010001L) * 0x1000200040008000L >>> 60) << 4 * i;
        }
        return out;
    }

    private long oddRows(final int word) {
        long out = 0L;
        for (int opacities = this.oddLevels; opacities != 0; opacities &= opacities - 1) {
            out |= this.odds[Integer.numberOfTrailingZeros(opacities)][word];
        }
        return out;
    }

    /** Light of this level comes over the border into one of the blocks that are {@link #waiting}. */
    void enter(final int s, final int y, final int d, final int i, final int level) {
        final int x = d == EAST ? 0 : d == WEST ? 15 : i;
        final int z = d == SOUTH ? 0 : d == NORTH ? 15 : i;
        final int word = 4 + (s << 6) + (y << 2) + (z >> 2);
        final int bit = (z & 3) << 4 | x;
        int left = level - 1;
        if ((this.odd >>> s & 1L) != 0L && (this.open[word] >>> bit & 1L) == 0L) {
            for (int opacities = this.oddLevels; opacities != 0; opacities &= opacities - 1) {
                final int opacity = Integer.numberOfTrailingZeros(opacities);
                if ((this.odds[opacity][word] >>> bit & 1L) != 0L) {
                    left = level - opacity;
                }
            }
        }
        if (left > 0) {
            this.later(left, word, 1L << bit);
        }
    }

    boolean isShaped(final int s) {
        return (this.shaped >>> s & 1L) != 0L;
    }

    // ---- the rounds

    void spread() {
        final long inside = this.usable & ~this.bright;
        final long spreading = inside & ~this.shut;
        this.add(this.front, 15, 0L);
        for (int level = 14; level > 0; --level) {
            final long[] from = this.front;
            final long[] into = this.next;
            final long before = this.active;
            long marked = 0L;
            if (before != 0L) {
                marked = (before | this.above | this.below) & spreading;
                for (long left = marked; left != 0L; left &= left - 1L) {
                    final int s = Long.numberOfTrailingZeros(left);
                    this.read(s);
                }
                for (long left = marked; left != 0L; left &= left - 1L) {
                    final int s = Long.numberOfTrailingZeros(left);
                    final int at = 4 + (s << 6);
                    if (((this.shaped | this.shaped << 1 | this.shaped >>> 1) >>> s & 1L) != 0L) {
                        this.spreadAlongShapes(from, into, at);
                    } else {
                        spread(from, into, this.open, this.seen, at);
                    }
                    if ((this.odd >>> s & 1L) != 0L) {
                        this.spreadIntoOdd(from, at, level + 1);
                    }
                }
                for (long left = before; left != 0L; left &= left - 1L) {
                    final int at = 4 + (Long.numberOfTrailingZeros(left) << 6);
                    Arrays.fill(from, at, at + 64, 0L);
                }
            } else if ((this.laterLevels & (2 << level) - 1) == 0) {
                return;
            }
            this.active = this.above = this.below = 0L;
            this.add(into, level, marked);
            this.front = into;
            this.next = from;
        }
        for (long left = this.active; left != 0L; left &= left - 1L) {
            final int at = 4 + (Long.numberOfTrailingZeros(left) << 6);
            Arrays.fill(this.front, at, at + 64, 0L);
        }
        this.active = this.above = this.below = 0L;
    }

    /** Takes the blocks that get this level in another way, and remembers all that got it. */
    private void add(final long[] rows, final int level, long marked) {
        final int[] words = this.laterWords[level];
        final long[] bits = this.laterBits[level];
        for (int i = 0, count = this.laterCount[level]; i < count; ++i) {
            final int w = words[i];
            rows[w] |= bits[i] & ~this.seen[w];
            marked |= 1L << (w - 4 >> 6);
        }
        for (long left = marked; left != 0L; left &= left - 1L) {
            final int s = Long.numberOfTrailingZeros(left);
            if (this.advance(rows, s)) {
                this.mark(rows, 4 + (s << 6), level);
                this.touched |= 1L << s;
            }
        }
    }

    private void mark(final long[] rows, final int at, final int level) {
        or(this.seen, rows, at);
        for (int i = 0; i < 4; ++i) {
            if ((level >>> i & 1) != 0) {
                or(this.level[i], rows, at);
            }
        }
    }

    private static void spread(final long[] f, final long[] n, final long[] open, final long[] seen, final int at) {
        for (int w = at, end = at + 64; w < end; w += 4) {
            final long f0 = f[w];
            final long f1 = f[w + 1];
            final long f2 = f[w + 2];
            final long f3 = f[w + 3];
            n[w] = ((f0 << 1 & NOT_WEST) | (f0 >>> 1 & NOT_EAST) | f0 << 16 | f0 >>> 16 | f1 << 48 | f[w - 4] | f[w + 4]) & open[w] & ~seen[w];
            n[w + 1] = ((f1 << 1 & NOT_WEST) | (f1 >>> 1 & NOT_EAST) | f1 << 16 | f1 >>> 16 | f0 >>> 48 | f2 << 48 | f[w - 3] | f[w + 5]) & open[w + 1] & ~seen[w + 1];
            n[w + 2] = ((f2 << 1 & NOT_WEST) | (f2 >>> 1 & NOT_EAST) | f2 << 16 | f2 >>> 16 | f1 >>> 48 | f3 << 48 | f[w - 2] | f[w + 6]) & open[w + 2] & ~seen[w + 2];
            n[w + 3] = ((f3 << 1 & NOT_WEST) | (f3 >>> 1 & NOT_EAST) | f3 << 16 | f3 >>> 16 | f2 >>> 48 | f[w - 1] | f[w + 7]) & open[w + 3] & ~seen[w + 3];
        }
    }

    private long reached(final long[] from, final int w) {
        long all = 0L;
        for (int d = 0; d < 6; ++d) {
            final long[] out = this.full[d];
            final long leaving = switch (d) {
                case EAST -> (from[w] & ~out[w]) << 1 & NOT_WEST;
                case WEST -> (from[w] & ~out[w]) >>> 1 & NOT_EAST;
                case SOUTH -> (from[w] & ~out[w]) << 16 | ((w & 3) == 0 ? 0L : (from[w - 1] & ~out[w - 1]) >>> 48);
                case NORTH -> (from[w] & ~out[w]) >>> 16 | ((w & 3) == 3 ? 0L : (from[w + 1] & ~out[w + 1]) << 48);
                case UP -> from[w - 4] & ~out[w - 4];
                default -> from[w + 4] & ~out[w + 4];
            };
            all |= leaving & ~this.full[d ^ 1][w] & ~this.pair[d][w];
        }
        return all;
    }

    private void spreadAlongShapes(final long[] from, final long[] into, final int at) {
        for (int w = at, end = at + 64; w < end; ++w) {
            into[w] = this.reached(from, w) & this.open[w] & ~this.seen[w];
        }
    }

    private void spreadIntoOdd(final long[] from, final int at, final int level) {
        for (int opacities = this.oddLevels; opacities != 0; opacities &= opacities - 1) {
            final int opacity = Integer.numberOfTrailingZeros(opacities);
            if (level <= opacity) {
                return;
            }
            final long[] rows = this.odds[opacity];
            for (int w = at, end = at + 64; w < end; ++w) {
                if (rows[w] != 0L) {
                    final long bits = this.reached(from, w) & rows[w] & ~this.seen[w];
                    if (bits != 0L) {
                        this.later(level - opacity, w, bits);
                    }
                }
            }
        }
    }

    // ---- the result

    boolean isBright(final int s) {
        return (this.bright >>> s & 1L) != 0L;
    }

    /** Whether anything in this section has light. */
    boolean isLit(final int s) {
        if (((this.bright | this.touched) >>> s & 1L) == 0L) {
            return false;
        }
        if (this.isBright(s)) {
            return true;
        }
        long any = 0L;
        for (int w = 4 + (s << 6), end = w + 64; w < end; ++w) {
            any |= this.seen[w];
        }
        return any != 0L;
    }

    /** The levels of a section as Starlight and the network want them. */
    void write(final int s, final byte[] into) {
        if (this.isBright(s)) {
            Arrays.fill(into, (byte) -1);
            return;
        }
        final long[] l0 = this.level[0], l1 = this.level[1], l2 = this.level[2], l3 = this.level[3];
        int at = 0;
        for (int w = 4 + (s << 6), end = w + 64; w < end; ++w) {
            final long a = l0[w], b = l1[w], c = l2[w], d = l3[w];
            if ((a | b | c | d) == 0L || (a & b & c & d) == -1L) {
                for (int i = 0; i < 4; ++i, at += 8) {
                    LONG.set(into, at, a);
                }
                continue;
            }
            for (int r = 0; r < 64; r += 16, at += 8) {
                LONG.set(into, at, spaced((int) (a >>> r)) | spaced((int) (b >>> r)) << 1 | spaced((int) (c >>> r)) << 2 | spaced((int) (d >>> r)) << 3);
            }
        }
    }

    /** 16 bits, each at the place of the lowest bit of a level. */
    static long spaced(final int row) {
        long t = row & 0xFFFFL;
        t = (t | t << 24) & 0x000000FF000000FFL;
        t = (t | t << 12) & 0x000F000F000F000FL;
        t = (t | t << 6) & 0x0303030303030303L;
        return (t | t << 3) & 0x1111111111111111L;
    }
}
