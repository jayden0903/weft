package weft.worldgen;

import ca.spottedleaf.moonrise.patches.starlight.chunk.StarlightChunk;
import ca.spottedleaf.moonrise.patches.starlight.light.BlockStarLightEngine;
import ca.spottedleaf.moonrise.patches.starlight.light.SWMRNibbleArray;
import ca.spottedleaf.moonrise.patches.starlight.light.SkyStarLightEngine;
import ca.spottedleaf.moonrise.patches.starlight.light.StarLightEngine;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.BlockGetter;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.ChunkAccess;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.LightChunk;
import net.minecraft.world.level.chunk.LightChunkGetter;
import weft.Switch;
import weft.Verify;

/**
 * The light of a new chunk: {@link LightRows} finds the levels of its own blocks, this class does the rest between the chunk and its neighbours, and leaves Starlight's arrays as
 * Starlight would have left them. Which sections have an array, and what neighbours get because of the new blocks, stays with Starlight, and so does everything that happens to the
 * light later.
 *
 * <p>Starlight lights the chunk alone, compares every block at the border with what its neighbours give it, and repairs what is wrong. Here the light of the neighbours comes in
 * before the rounds, so the chunk is right at once. Then:</p>
 * <ul>
 * <li>Light that goes out: the blocks of the neighbours that get more than they have are put into Starlight's queue. It is short.</li>
 * <li>Light of the neighbours that nothing supports any more, or that never arrived: only possible in sections that did not get their light in this way or were filled in later
 * ({@link SWMRNibbleArray#weft$trust}). For these Starlight checks the borders as always.</li>
 * </ul>
 *
 * <p>Exact: every level and every state of an array is that of Starlight, whatever the order of the chunks. A thread that lights chunks keeps about 400 KB for it.</p>
 *
 * <p>Starlight does everything if the world is too high for {@link LightRows#MOST_SECTIONS}, next to a chunk that came from the disk, for the rare hidden arrays, where a chunk had
 * light before and was not stored (a plugin can ask for that), and where full light of the sky ends above empty sections that only some of the chunks around have an array for.</p>
 */
public final class NewChunkLight {

    public static final Switch SWITCH = Switch.of("gen.lightrows", true);

    private static final ThreadLocal<NewChunkLight> OWN = ThreadLocal.withInitial(NewChunkLight::new);

    private static final int CENTRE = 4; // of 3x3 chunks, x first
    // by direction of Starlight: east, west, south, north
    private static final int[] NEIGHBOUR = {5, 3, 7, 1};
    private static final int[] BESIDE = {3, 3, 1, 1}; // from a neighbour to the chunks next to it along the border

    private final LightRows rows = new LightRows();
    private boolean ready;

    private final byte[][] levels = new byte[9 * LightRows.MOST_SECTIONS][];
    private final long[] present = new long[9]; // sections with an array
    private final long[] fromAbove = new long[9]; // SWMRNibbleArray.WEFT_FROM_ABOVE
    private int known; // chunks that have light
    /** Something around the chunk is not as this class would have left it. */
    private boolean strange;
    private boolean undone;
    private boolean didSky;
    private boolean didBlocks;

    /** What crosses the borders on the side of the neighbours before anything has changed: per direction, section and height 16 levels. */
    private final long[][] outside = new long[4][LightRows.MOST_SECTIONS * 16];
    private final long[] outsideRead = new long[4];

    /** Sections of the chunk whose arrays were filled at once, so that they do not look changed. */
    private long filled;

    private NewChunkLight() {
    }

    // ---- called by StarLightInterface and the light engines

    /** Before both kinds of light. The engines find the result in {@link StarLightEngine#weft$rows}. Null: Starlight does it. */
    public static NewChunkLight prepare(final ChunkAccess chunk) {
        if (!SWITCH.on()) {
            return null;
        }
        final NewChunkLight own = OWN.get();
        own.didSky = own.didBlocks = false;
        own.ready = own.rows.blocks(chunk.getSections());
        return own.ready ? own : null;
    }

    public void finish() {
        if (this.ready) {
            this.ready = false;
            this.rows.forget();
            Arrays.fill(this.levels, null);
        }
    }

    /** Instead of the light step of the engine for the sky. False: nothing has happened yet. */
    public boolean sky(final SkyStarLightEngine engine, final LightChunkGetter access, final ChunkAccess chunk) {
        final int count = chunk.getSections().length + 2;
        final int lowest = engine.weft$lowest();
        final int chunkX = chunk.getPos().x;
        final int chunkZ = chunk.getPos().z;
        this.filled = 0L;
        engine.weft$hideNull(chunk);
        this.gather(engine, chunkX, chunkZ, count);
        if (this.strange || this.isForgotten(engine, chunkX, chunkZ)) {
            return false;
        }
        final int entered = this.rows.sky();
        final long mixed = this.mixed() & ~(1L << count - 1);
        if (mixed != 0L) {
            // empty air between chunks with an array and chunks without: Starlight lets light pass there and forgets it afterwards
            if ((mixed & (1L << entered) - 1L) != 0L) {
                return false;
            }
            for (long left = mixed; left != 0L; ) {
                final int s = 63 - Long.numberOfLeadingZeros(left);
                left ^= 1L << s;
                engine.weft$fillNull(chunkX, lowest + s, chunkZ);
            }
            this.gather(engine, chunkX, chunkZ, count);
        }
        final int highest = this.rows.highest();
        final long mine = this.present[CENTRE];
        this.rows.only(mine);
        final long checked = highest < 0 ? 0L : (2L << highest) - 1L; // above it everything has full light
        this.come(engine, chunkX, chunkZ, lowest, checked);
        this.rows.spread();
        this.write(engine, chunkX, chunkZ, lowest, mine & checked);
        this.go(engine, chunkX, chunkZ, lowest, mine);
        engine.weft$increase(access);
        if (!(this.undone = this.isMistaken(engine, access, chunkX, chunkZ, lowest, checked))) {
            this.check(engine, access, chunk, lowest, checked);
        }
        this.didSky = !this.undone;
        return true;
    }

    /** Instead of the light step of the engine for blocks. */
    public boolean block(final BlockStarLightEngine engine, final LightChunkGetter access, final ChunkAccess chunk) {
        final int count = chunk.getSections().length + 2;
        final int lowest = engine.weft$lowest();
        final int chunkX = chunk.getPos().x;
        final int chunkZ = chunk.getPos().z;
        this.filled = 0L;
        this.gather(engine, chunkX, chunkZ, count);
        if (this.strange || this.isForgotten(engine, chunkX, chunkZ)) {
            return false;
        }
        final long mine = this.present[CENTRE];
        this.rows.sources();
        this.come(engine, chunkX, chunkZ, lowest, -1L);
        this.rows.spread();
        this.write(engine, chunkX, chunkZ, lowest, mine);
        this.go(engine, chunkX, chunkZ, lowest, mine);
        engine.weft$increase(access);
        this.undone = this.isMistaken(engine, access, chunkX, chunkZ, lowest, -1L);
        this.didBlocks = !this.undone;
        return true;
    }

    /** Makes the result visible, and tells the world once per chunk. */
    public void publish(final StarLightEngine engine, final LightChunkGetter access, final ChunkAccess chunk, final LightLayer layer) {
        final SWMRNibbleArray[] nibbles = engine.weft$nibbles();
        final int count = chunk.getSections().length + 2;
        final int lowest = engine.weft$lowest();
        for (int dz = -1; dz <= 1; ++dz) {
            for (int dx = -1; dx <= 1; ++dx) {
                long changed = (dx | dz) == 0 ? this.filled : 0L;
                int at = engine.weft$index(chunk.getPos().x + dx, lowest, chunk.getPos().z + dz);
                for (int s = 0; s < count; ++s, at += 25) {
                    final SWMRNibbleArray nibble = nibbles[at];
                    if (nibble != null && nibble.updateVisible()) {
                        changed |= 1L << s;
                    }
                }
                if (changed != 0L) {
                    access.weft$onLightUpdates(layer, chunk.getPos().x + dx, chunk.getPos().z + dz, lowest, changed);
                }
            }
        }
    }

    // ---- the neighbours

    private void gather(final StarLightEngine engine, final int chunkX, final int chunkZ, final int count) {
        final SWMRNibbleArray[] nibbles = engine.weft$nibbles();
        this.known = 0;
        this.strange = this.undone = false;
        Arrays.fill(this.outsideRead, 0L);
        for (int k = 0; k < 9; ++k) {
            long present = 0L;
            long fromAbove = 0L;
            if (engine.weft$isKnown(chunkX + k % 3 - 1, chunkZ + k / 3 - 1)) {
                this.known |= 1 << k;
                int at = engine.weft$index(chunkX + k % 3 - 1, engine.weft$lowest(), chunkZ + k / 3 - 1);
                for (int s = 0; s < count; ++s, at += 25) {
                    final SWMRNibbleArray nibble = nibbles[at];
                    byte[] levels = null;
                    if (nibble != null) {
                        present |= 1L << s;
                        levels = nibble.weft$levels();
                        if (k != CENTRE) {
                            fromAbove |= nibble.weft$trust == SWMRNibbleArray.WEFT_FROM_ABOVE ? 1L << s : 0L;
                            this.strange |= nibble.weft$trust == SWMRNibbleArray.WEFT_UNKNOWN || nibble.isHiddenUpdating();
                        }
                    }
                    this.levels[k << 6 | s] = levels;
                }
            } else {
                Arrays.fill(this.levels, k << 6, (k << 6) + count, null);
            }
            this.present[k] = present;
            this.fromAbove[k] = fromAbove;
        }
    }

    /**
     * Whether a chunk around still has light of a chunk that is gone: this one has had light before, or one beside it. Nothing took that light back, because usually a chunk
     * comes back from the disk with the light it had.
     */
    private boolean isForgotten(final StarLightEngine engine, final int chunkX, final int chunkZ) {
        final int lit = this.known & ~(1 << CENTRE);
        for (int left = lit; left != 0; left &= left - 1) {
            final int k = Integer.numberOfTrailingZeros(left);
            for (int met = engine.weft$met(chunkX + k % 3 - 1, chunkZ + k / 3 - 1); met != 0; met &= met - 1) {
                final int other = Integer.numberOfTrailingZeros(met);
                final int x = k % 3 + other % 3 - 1;
                final int z = k / 3 + other / 3 - 1;
                if (x >= 0 && x < 3 && z >= 0 && z < 3 && (lit >>> x + 3 * z & 1) == 0) {
                    return true;
                }
            }
        }
        return false;
    }

    /** Heights at which some of the chunks have an array and some have none. */
    private long mixed() {
        long some = 0L;
        long all = -1L;
        for (int known = this.known; known != 0; known &= known - 1) {
            final int k = Integer.numberOfTrailingZeros(known);
            some |= this.present[k];
            all &= this.present[k];
        }
        return some & ~all;
    }

    /** 16 levels along a border, a layer of blocks at x or at z. */
    private static long row(final byte[] levels, final int y, final boolean alongX, final int layer) {
        final int row = y << 7;
        if (alongX) { // the border is crossed along x, so the blocks lie along z
            final int at = row + (layer >> 1);
            final int shift = (layer & 1) << 2;
            long out = 0L;
            for (int z = 0; z < 16; ++z) {
                out |= (long) (levels[at + (z << 3)] >>> shift & 15) << (z << 2);
            }
            return out;
        }
        return (long) LightRows.LONG.get(levels, row + (layer << 3));
    }

    private void readOutside(final int d, final int s) {
        if ((this.outsideRead[d] >>> s & 1L) != 0L) {
            return;
        }
        this.outsideRead[d] |= 1L << s;
        final byte[] levels = this.levels[NEIGHBOUR[d] << 6 | s];
        final long[] into = this.outside[d];
        for (int y = 0; y < 16; ++y) {
            into[s << 4 | y] = levels == null ? 0L : row(levels, y, d < 2, d == LightRows.EAST || d == LightRows.SOUTH ? 0 : 15);
        }
    }

    // four bits each: which of them are more than those of the other number, at the highest bit
    static long more(final long a, final long b) {
        final long low = 0x0F0F0F0F0F0F0F0FL;
        final long high = 0x8080808080808080L;
        final long even = (a & low | high) - (b & low) - 0x0101010101010101L & high;
        final long odd = (a >>> 4 & low | high) - (b >>> 4 & low) - 0x0101010101010101L & high;
        return even >>> 4 | odd;
    }

    /** Light that comes in. */
    private void come(final StarLightEngine engine, final int chunkX, final int chunkZ, final int lowest, final long sections) {
        for (int d = 0; d < 4; ++d) {
            final int k = NEIGHBOUR[d];
            final int into = d ^ 1;
            final int nx = chunkX + k % 3 - 1;
            final int nz = chunkZ + k / 3 - 1;
            for (long left = this.present[k] & this.present[CENTRE] & sections; left != 0L; left &= left - 1L) {
                final int s = Long.numberOfTrailingZeros(left);
                if (this.levels[k << 6 | s] == null || !this.rows.takes(s)) {
                    continue;
                }
                this.readOutside(d, s);
                int shapes = 0; // 0 not asked yet
                for (int y = 0; y < 16; ++y) {
                    final long row = this.outside[d][s << 4 | y];
                    final long bright = more(row, 0x1111111111111111L);
                    if (bright == 0L) {
                        continue;
                    }
                    final int waiting = this.rows.waiting(s, y, into);
                    if (waiting == 0) {
                        continue;
                    }
                    for (long cells = bright & LightRows.spaced(waiting) << 3; cells != 0L; cells &= cells - 1L) {
                        final int i = Long.numberOfTrailingZeros(cells) >> 2;
                        if (shapes == 0) {
                            shapes = LightRows.mayBeShaped(engine.weft$section(nx, lowest + s, nz)) ? 2 : 1;
                        }
                        if (shapes == 2 && !this.comesIn(engine, chunkX, lowest + s, chunkZ, d, y, i)) {
                            continue;
                        }
                        this.rows.enter(s, y, into, i, (int) (row >>> (i << 2)) & 15);
                    }
                }
            }
        }
    }

    private boolean comesIn(final StarLightEngine engine, final int chunkX, final int sectionY, final int chunkZ, final int d, final int y, final int i) {
        final int x = d == LightRows.EAST ? 15 : d == LightRows.WEST ? 0 : i;
        final int z = d == LightRows.SOUTH ? 15 : d == LightRows.NORTH ? 0 : i;
        final int ox = d == LightRows.EAST ? 1 : d == LightRows.WEST ? -1 : 0;
        final int oz = d == LightRows.SOUTH ? 1 : d == LightRows.NORTH ? -1 : 0;
        final int blockY = sectionY << 4 | y;
        final BlockState from = engine.weft$state((chunkX << 4 | x) + ox, blockY, (chunkZ << 4 | z) + oz);
        return !LightRows.isShaped(from) || LightRows.passes(from, engine.weft$state(chunkX << 4 | x, blockY, chunkZ << 4 | z), d ^ 1);
    }

    private void write(final StarLightEngine engine, final int chunkX, final int chunkZ, final int lowest, final long sections) {
        for (long left = sections; left != 0L; left &= left - 1L) {
            final int s = Long.numberOfTrailingZeros(left);
            if (this.rows.isLit(s)) {
                final byte[] levels = new byte[SWMRNibbleArray.ARRAY_SIZE];
                this.rows.write(s, levels);
                engine.weft$nibbles()[engine.weft$index(chunkX, lowest + s, chunkZ)].weft$fill(levels);
                this.levels[CENTRE << 6 | s] = levels;
                this.filled |= 1L << s;
            }
        }
    }

    /** Light that goes out: puts the blocks at the border that give their neighbour more than it has into Starlight's queue. */
    private void go(final StarLightEngine engine, final int chunkX, final int chunkZ, final int lowest, final long sections) {
        for (int d = 0; d < 4; ++d) {
            final int k = NEIGHBOUR[d];
            final boolean alongX = d < 2;
            final int layer = d == LightRows.EAST || d == LightRows.SOUTH ? 15 : 0;
            for (long left = this.present[k] & sections; left != 0L; left &= left - 1L) {
                final int s = Long.numberOfTrailingZeros(left);
                final byte[] mine = this.levels[CENTRE << 6 | s];
                if (mine == null) {
                    continue;
                }
                final boolean bright = this.rows.isBright(s);
                this.readOutside(d, s);
                for (int y = 0; y < 16; ++y) {
                    final long theirs = this.outside[d][s << 4 | y];
                    if (theirs == -1L) {
                        continue;
                    }
                    final long row = bright ? -1L : row(mine, y, alongX, layer);
                    long cells = more(row, theirs);
                    if (cells == 0L) {
                        continue;
                    }
                    // more by two at least: those that are less than 15 are compared with one more
                    final long notFull = more(-1L, theirs);
                    cells &= notFull & more(row, theirs + (notFull >>> 3));
                    for (; cells != 0L; cells &= cells - 1L) {
                        final int i = Long.numberOfTrailingZeros(cells) >> 2;
                        engine.weft$goOut(chunkX << 4 | (alongX ? layer : i), lowest + s << 4 | y, chunkZ << 4 | (alongX ? i : layer), (int) (row >>> (i << 2)) & 15, d);
                    }
                }
            }
        }
    }

    // ---- what the neighbours had before

    /**
     * Only light of the sky needs this: arrays come and go with the blocks around them, and light that was in them stays behind in the next section, or never arrived. Light of
     * blocks does not reach that far.
     */
    private void check(final StarLightEngine engine, final LightChunkGetter access, final ChunkAccess chunk, final int lowest, final long sections) {
        long unsure = 0L;
        for (int d = 0; d < 4; ++d) {
            final int k = NEIGHBOUR[d];
            final long own = this.fromAbove[k];
            unsure |= (own | own << 1 | own >>> 1 | this.fromAbove[k + BESIDE[d]] | this.fromAbove[k - BESIDE[d]]) & this.present[k];
        }
        unsure &= sections & this.present[CENTRE];
        boolean repair = false;
        for (long left = unsure; left != 0L; ) {
            final int s = 63 - Long.numberOfLeadingZeros(left);
            left ^= 1L << s;
            engine.weft$checkEdge(access, chunk, lowest + s);
            repair = true;
        }
        for (int d = 0; d < 4; ++d) {
            for (long left = this.present[NEIGHBOUR[d]] & this.present[CENTRE] & sections & ~unsure; left != 0L; left &= left - 1L) {
                final int s = Long.numberOfTrailingZeros(left);
                if (this.levels[NEIGHBOUR[d] << 6 | s] != null) {
                    repair |= this.support(engine, access, chunk, lowest, d, s);
                }
            }
        }
        if (repair) {
            engine.weft$decrease(access);
        }
    }

    /**
     * Whether there is light at the border of a neighbour that no block around it gives, which happens where an array was taken away because everything around it is empty.
     */
    private boolean support(final StarLightEngine engine, final LightChunkGetter access, final ChunkAccess chunk, final int lowest, final int d, final int s) {
        final int k = NEIGHBOUR[d];
        final byte[] theirs = this.levels[k << 6 | s];
        final byte[] mine = this.levels[CENTRE << 6 | s];
        final boolean alongX = d < 2;
        final int near = d == LightRows.EAST || d == LightRows.SOUTH ? 0 : 15;
        final long[] outside = this.outside[d];
        boolean repair = false;
        this.readOutside(d, s);
        for (int y = 0; y < 16; ++y) {
            final long row = outside[s << 4 | y];
            if (row == 0L || row == -1L) {
                continue;
            }
            long alone = more(row, 0L) & more(-1L, row);
            alone &= ~(more(row << 4, row) | more(row >>> 4, row));
            if (alone != 0L && y < 15) {
                alone &= ~more(outside[s << 4 | y + 1], row);
            }
            if (alone != 0L && y > 0) {
                alone &= ~more(outside[s << 4 | y - 1], row);
            }
            if (alone != 0L && mine != null) {
                alone &= ~more(this.rows.isBright(s) ? -1L : row(mine, y, alongX, 15 - near), row);
            }
            if (alone != 0L) {
                alone &= ~more(row(theirs, y, alongX, near == 0 ? 1 : 14), row);
            }
            for (; alone != 0L; alone &= alone - 1L) {
                final int i = Long.numberOfTrailingZeros(alone) >> 2;
                final int x = (chunk.getPos().x + k % 3 - 1 << 4) + (alongX ? near : i);
                final int z = (chunk.getPos().z + k / 3 - 1 << 4) + (alongX ? i : near);
                repair |= engine.weft$check(access, x, lowest + s << 4 | y, z);
            }
        }
        return repair;
    }

    /** After the light step of an engine: Starlight has to do it again, from the start. */
    public boolean isUndone() {
        return this.undone;
    }

    /**
     * Starlight's check of a border does not ask whether the block itself hides the side that light comes from. So it tries to light such blocks, which changes nothing, except
     * that a dark section gets an array full of zeros. A client is told about that, so it has to be the same here. This says if that is possible: whether it happens depends on
     * what Starlight has done until then.
     */
    private boolean isMistaken(final StarLightEngine engine, final LightChunkGetter access, final int chunkX, final int chunkZ, final int lowest, final long sections) {
        final SWMRNibbleArray[] nibbles = engine.weft$nibbles();
        for (int d = 0; d < 4; ++d) {
            final int k = NEIGHBOUR[d];
            final int nx = chunkX + k % 3 - 1;
            final int nz = chunkZ + k / 3 - 1;
            for (long left = this.present[k] & this.present[CENTRE] & sections; left != 0L; left &= left - 1L) {
                final int s = Long.numberOfTrailingZeros(left);
                final boolean dark = nibbles[engine.weft$index(chunkX, lowest + s, chunkZ)].weft$levels() == null;
                if (dark == (nibbles[engine.weft$index(nx, lowest + s, nz)].weft$levels() == null)) {
                    continue; // both dark: not checked, both lit: nothing to see
                }
                final int cx = dark ? chunkX : nx;
                final int cz = dark ? chunkZ : nz;
                if (!LightRows.mayBeShaped(engine.weft$section(cx, lowest + s, cz))) {
                    continue;
                }
                final int layer = (d == LightRows.EAST || d == LightRows.SOUTH) == dark ? 15 : 0;
                for (int i = 0; i < 256; ++i) {
                    final int x = cx << 4 | (d < 2 ? layer : i & 15);
                    final int z = cz << 4 | (d < 2 ? i & 15 : layer);
                    final int y = lowest + s << 4 | i >> 4;
                    if (LightRows.isShaped(engine.weft$state(x, y, z)) && engine.weft$isWrong(access, x, y, z)) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    // ---- verify mode: Starlight on the same chunk, from the same start

    /** Lights the chunk in both ways and compares every array of the 3x3 chunks. What this class has found stays. */
    public static void verify(final LightChunkGetter access, final ChunkAccess chunk, final Boolean[] empty, final SkyStarLightEngine sky, final BlockStarLightEngine block) {
        final Recorder own = new Recorder(access);
        final Recorder paper = new Recorder(access);
        final Arrays3x3 before = new Arrays3x3(access, chunk);
        final NewChunkLight rows = prepare(chunk);
        light(own, chunk, empty.clone(), sky, block, rows);
        if (rows != null) { // how many chunks go which way
            if (sky != null) {
                Verify.check("gen.lightrows sky by " + (rows.didSky ? "rows" : "Starlight"), true, null);
            }
            Verify.check("gen.lightrows blocks by " + (rows.didBlocks ? "rows" : "Starlight"), true, null);
        }
        final Arrays3x3 result = new Arrays3x3(access, chunk);
        before.putBack();
        light(paper, chunk, empty.clone(), sky, block, null);
        final Arrays3x3 expected = new Arrays3x3(access, chunk);
        expected.compare(result, before, own.told, paper.told);
        result.putBack();
        for (final Runnable told : own.calls) {
            told.run();
        }
    }

    /** Both kinds of light of a new chunk. */
    public static void light(final LightChunkGetter access, final ChunkAccess chunk, final Boolean[] empty, final SkyStarLightEngine sky, final BlockStarLightEngine block,
                             final NewChunkLight rows) {
        try {
            if (sky != null) {
                sky.weft$rows = rows;
                sky.light(access, chunk, empty);
            }
            if (block != null) {
                block.weft$rows = rows;
                block.light(access, chunk, empty);
            }
        } catch (final Throwable failed) {
            OWN.remove(); // half a chunk is in it
            throw failed;
        } finally {
            if (sky != null) {
                sky.weft$rows = null;
            }
            if (block != null) {
                block.weft$rows = null;
            }
            if (rows != null) {
                rows.finish();
            }
        }
    }

    private static final class Recorder implements LightChunkGetter {
        private final LightChunkGetter access;
        final java.util.Set<String> told = new java.util.TreeSet<>();
        final List<Runnable> calls = new ArrayList<>();

        Recorder(final LightChunkGetter access) {
            this.access = access;
        }

        @Override
        public LightChunk getChunkForLighting(final int chunkX, final int chunkZ) {
            return this.access.getChunkForLighting(chunkX, chunkZ);
        }

        @Override
        public void onLightUpdate(final LightLayer layer, final SectionPos pos) {
            this.told.add(name(layer, pos.x(), pos.y(), pos.z()));
        }

        @Override
        public void weft$onLightUpdates(final LightLayer layer, final int chunkX, final int chunkZ, final int lowest, final long sections) {
            LightChunkGetter.super.weft$onLightUpdates(layer, chunkX, chunkZ, lowest, sections);
            this.calls.add(() -> this.access.weft$onLightUpdates(layer, chunkX, chunkZ, lowest, sections));
        }

        static String name(final LightLayer layer, final int x, final int y, final int z) {
            return layer + " " + x + " " + z + " section " + y;
        }

        @Override
        public BlockGetter getLevel() {
            return this.access.getLevel();
        }
    }

    /** All that Starlight keeps of 3x3 chunks. */
    private static final class Arrays3x3 {
        private final ChunkAccess chunk;
        private final ChunkAccess[] chunks = new ChunkAccess[9];
        private final SWMRNibbleArray[][] nibbles = new SWMRNibbleArray[18][];
        private final SWMRNibbleArray.Weft$Copy[][] copies = new SWMRNibbleArray.Weft$Copy[18][];
        private final boolean[][] empty = new boolean[18][];

        Arrays3x3(final LightChunkGetter access, final ChunkAccess chunk) {
            this.chunk = chunk;
            for (int k = 0; k < 9; ++k) {
                final ChunkAccess at = k == CENTRE ? chunk : (ChunkAccess) access.getChunkForLighting(chunk.getPos().x + k % 3 - 1, chunk.getPos().z + k / 3 - 1);
                this.chunks[k] = at;
                if (at == null) {
                    continue;
                }
                for (int kind = 0; kind < 2; ++kind) {
                    final StarlightChunk light = (StarlightChunk) at;
                    final SWMRNibbleArray[] all = kind == 0 ? light.starlight$getSkyNibbles() : light.starlight$getBlockNibbles();
                    this.empty[k * 2 + kind] = kind == 0 ? light.starlight$getSkyEmptinessMap() : light.starlight$getBlockEmptinessMap();
                    this.nibbles[k * 2 + kind] = all;
                    if (all != null) {
                        this.copies[k * 2 + kind] = Arrays.stream(all).map(SWMRNibbleArray::weft$copy).toArray(SWMRNibbleArray.Weft$Copy[]::new);
                    }
                }
            }
        }

        void putBack() {
            for (int i = 0; i < 18; ++i) {
                if (this.chunks[i / 2] == null || this.nibbles[i] == null) {
                    continue;
                }
                for (int s = 0; s < this.nibbles[i].length; ++s) {
                    this.nibbles[i][s].weft$putBack(this.copies[i][s]);
                }
                if (i / 2 == CENTRE) {
                    final StarlightChunk light = (StarlightChunk) this.chunks[i / 2];
                    if ((i & 1) == 0) {
                        light.starlight$setSkyNibbles(this.nibbles[i]);
                        light.starlight$setSkyEmptinessMap(this.empty[i]);
                    } else {
                        light.starlight$setBlockNibbles(this.nibbles[i]);
                        light.starlight$setBlockEmptinessMap(this.empty[i]);
                    }
                }
            }
        }

        void compare(final Arrays3x3 own, final Arrays3x3 before, final java.util.Set<String> ownTold, final java.util.Set<String> paperTold) {
            final int lowest = this.chunk.getMinSectionY() - 1;
            for (int i = 0; i < 18; ++i) {
                if (this.nibbles[i] == null) {
                    continue;
                }
                final int k = i / 2;
                final LightLayer layer = (i & 1) == 0 ? LightLayer.SKY : LightLayer.BLOCK;
                final boolean sameEmpty = Arrays.equals(this.empty[i], own.empty[i]);
                Verify.check("gen.lightrows empty sections", sameEmpty, () -> layer + " " + this.chunks[k].getPos());
                for (int s = 0; s < this.nibbles[i].length; ++s) {
                    final SWMRNibbleArray.Weft$Copy a = this.copies[i][s];
                    final SWMRNibbleArray.Weft$Copy b = own.copies[i][s];
                    final int y = s + lowest;
                    final String where = k == CENTRE ? "own" : "neighbour";
                    Verify.check("gen.lightrows state " + where, a.state() == b.state() && a.visible() == b.visible() && !b.dirty(),
                        () -> layer + " " + this.chunk.getPos() + " in " + this.chunks[k].getPos() + " section " + y + ": Starlight " + a.state() + ", rows " + b.state() + ", before "
                            + (k == CENTRE ? "new" : before.copies[k * 2 + (layer == LightLayer.SKY ? 0 : 1)][y - lowest].state()));
                    int different = 0;
                    int first = -1;
                    for (int j = 0; j < 4096; ++j) {
                        if (a.level(j) != b.level(j)) {
                            first = different++ == 0 ? j : first;
                        }
                    }
                    final int count = different;
                    final int at = first;
                    Verify.check("gen.lightrows levels " + where, different == 0, () -> layer + " " + this.chunk.getPos() + " in " + this.chunks[k].getPos() + " section " + y + ": "
                        + count + " blocks, first " + (at & 15) + " " + (at >> 8) + " " + (at >> 4 & 15) + " Starlight " + a.level(at) + ", rows " + b.level(at));
                    // Starlight also tells about arrays in which it has written and that are as before, and not about all that it has taken away
                    final String name = Recorder.name(layer, this.chunks[k].getPos().x, y, this.chunks[k].getPos().z);
                    final boolean changed = k == CENTRE ? a.state() != 0 : !a.same(before.copies[i][s]);
                    Verify.check("gen.lightrows told", ownTold.contains(name) || !changed || !paperTold.contains(name), () -> name + ": Starlight " + paperTold.contains(name) + ", rows "
                        + ownTold.contains(name) + ", changed " + changed + " at " + this.chunk.getPos());
                }
            }
        }
    }
}
