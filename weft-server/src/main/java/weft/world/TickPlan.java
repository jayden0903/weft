package weft.world;

import java.util.Arrays;
import net.minecraft.util.RandomSource;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The rolls for lightning, ice and random ticks that succeed in one tick, drawn before the first chunk has its turn.
 *
 * <p>Some 500 blocks tick, nearly all in different chunks, and the way to each leads through six objects that were last used a tick
 * ago. Because the next blocks are known here, all of them can be fetched side by side, see {@link #prepare}. The sections in
 * which a roll fails are not touched at all: the table knows how many ticking blocks each has.</p>
 *
 * <p>A roll does not depend on what other chunks do, so it may be made early. If the ticking blocks of a chunk change before
 * its turn, then its rolls were made with the wrong chances. They are thrown away without having been used, and the
 * chunk rolls again at its turn. If they change during its turn, that happens to the rolls that are left.</p>
 */
final class TickPlan implements RandomTicks.Rolls {

    static final Switch SWITCH = Switch.of("tickplan", true);

    private static final int AHEAD = 16;
    static final int NONE = -1;

    private final TickTable table;
    private final RandomTicks randomTicks;
    private final RandomSource random;

    // the successful rolls, in the order of the rows and of the rolls of a chunk
    private int size;
    private int[] rows = new int[64];
    private int[] rolls = new int[64]; // see RandomTicks.walk
    private int[] places = new int[64]; // the block in its section, or NONE
    private int next;
    private int prepared; // up to here the places are drawn

    // the rows that roll again
    private int[] changed = new int[16];
    private int changedSize;

    private int row; // that has its turn
    private boolean rowChanged;
    private long touched; // written so that the compiler keeps the reads

    TickPlan(final TickTable table, final RandomTicks randomTicks) {
        this.table = table;
        this.randomTicks = randomTicks;
        this.random = randomTicks.random();
    }

    void draw() {
        this.size = 0;
        this.next = 0;
        this.prepared = 0;
        this.changedSize = 0;
        this.row = NONE;
        final Hazard hazard = this.randomTicks.hazard();
        final double[] risks = this.table.tickRisks();
        final int rows = this.table.size();
        for (int row = hazard.passAll(risks, 0, rows); row < rows; row = hazard.passAll(risks, row + 1, rows)) {
            if (this.table.countIfUnknown(row) && hazard.passes(risks[row])) {
                continue;
            }
            drawRow(this.table, row, hazard, this);
        }
    }

    /** The successful rolls of a row whose blocks are counted. */
    static void drawRow(final TickTable table, final int row, final Hazard hazard, final RandomTicks.Rolls rolls) {
        final int speed = table.speed();
        if (hazard.hits(table.thunder())) {
            rolls.add(row, 0);
        }
        final double ice = table.iceRisk(row);
        for (int i = 0; i < speed && ice != 0.0; ++i) {
            if (hazard.hits(ice)) {
                rolls.add(row, 1 + i);
            }
        }
        for (long left = speed <= 0 ? 0L : table.tickingSections(row); left != 0L; left &= left - 1) {
            final int section = Long.numberOfTrailingZeros(left);
            final double risk = RandomTicks.perSection(table.tickingBlocks(row, section));
            if (hazard.passes(risk * speed)) {
                continue;
            }
            for (int i = 0; i < speed; ++i) {
                if (hazard.hits(risk)) {
                    rolls.add(row, 1 + speed * (section + 1) + i);
                }
            }
        }
    }

    /** The section of a random tick, or NONE for lightning and ice. */
    static int sectionOf(final int roll, final int speed) {
        return roll > speed ? (roll - 1) / speed - 1 : NONE;
    }

    @Override
    public void add(final int row, final int roll) {
        if (this.size == this.rows.length) {
            this.rows = Arrays.copyOf(this.rows, 2 * this.size);
            this.rolls = Arrays.copyOf(this.rolls, 2 * this.size);
            this.places = Arrays.copyOf(this.places, 2 * this.size);
        }
        this.rows[this.size] = row;
        this.rolls[this.size++] = roll;
    }

    /** The next row after this one where something happens, or {@code end}. */
    int nextAfter(final int row, final int end) {
        while (this.next < this.size && this.rows[this.next] <= row) {
            ++this.next;
        }
        int found = this.next < this.size ? this.rows[this.next] : end;
        for (int i = 0; i < this.changedSize; ++i) {
            if (this.changed[i] > row) {
                found = Math.min(found, this.changed[i]);
            }
        }
        return found;
    }

    /** The chances of a chunk changed. */
    void changed(final int row) {
        if (row == this.row) {
            this.rowChanged = true;
        } else if (row > this.row && !this.isChanged(row)) {
            if (this.changedSize == this.changed.length) {
                this.changed = Arrays.copyOf(this.changed, 2 * this.changedSize);
            }
            this.changed[this.changedSize++] = row;
        }
    }

    private boolean isChanged(final int row) {
        for (int i = 0; i < this.changedSize; ++i) {
            if (this.changed[i] == row) {
                return true;
            }
        }
        return false;
    }

    /** The random ticks of a chunk. From now on until the next call its changes count for the rolls that are left. */
    void tick(final int row, final LevelChunk chunk) {
        final boolean again = this.isChanged(row);
        this.row = row;
        this.rowChanged = false;
        if (again) {
            this.table.countIfUnknown(row);
            if (!this.randomTicks.hazard().passes(this.table.tickRisks()[row])) {
                this.randomTicks.walk(chunk, this.table.speed(), this.table.thunder(), this.table.iceRisk(row), 0);
            }
            return;
        }
        final int speed = this.table.speed();
        final double thunder = this.table.thunder();
        final double ice = this.table.iceRisk(row);
        for (; this.next < this.size && this.rows[this.next] == row; ++this.next) {
            if (this.next >= this.prepared) { // rolls that were thrown away are skipped
                this.prepared = this.next;
                this.prepare();
            }
            final int roll = this.rolls[this.next];
            final int place = this.places[this.next];
            if (roll > speed) {
                final int section = sectionOf(roll, speed);
                if (Weft.VERIFY) {
                    verify(this.table, row, chunk, section, place);
                }
                if (place != NONE) {
                    this.randomTicks.tickBlock(chunk, section, chunk.getSections()[section], (short)place, this.random);
                }
            } else if (roll == 0) {
                this.randomTicks.strike(chunk);
            } else {
                this.randomTicks.freeze(chunk);
            }
            if (this.rowChanged) {
                this.randomTicks.walk(chunk, speed, thunder, ice, roll + 1);
                return;
            }
        }
    }

    /**
     * Draws the places of the next blocks and reads what their ticks will read first, one kind of object after the other. No branch
     * depends on what is read, so the processor waits for all blocks at once. Only the places are kept, and they are valid as long as the
     * list of the ticking blocks is.
     */
    private void prepare() {
        final int from = this.prepared;
        final int count = Math.min(AHEAD, this.size - from);
        this.prepared = from + count;
        final int speed = this.table.speed();
        // new arrays, because a reference that is written into an old object makes work for the garbage collector
        final LevelChunkSection[] sections = new LevelChunkSection[AHEAD];
        final PalettedContainer.Data<?>[] blocks = new PalettedContainer.Data<?>[AHEAD];
        for (int i = 0; i < count; ++i) {
            final int roll = this.rolls[from + i];
            final LevelChunkSection[] all = this.table.chunk(this.rows[from + i]).getSections();
            sections[i] = all[Math.max(sectionOf(roll, speed), 0)];
        }
        long touched = 0L;
        for (int i = 0; i < count; ++i) {
            blocks[i] = sections[i].states.data;
            touched += sections[i].weft$ticks();
        }
        for (int i = 0; i < count; ++i) {
            final int ticks = sections[i].weft$ticks();
            this.places[from + i] = this.rolls[from + i] <= speed || ticks == 0 ? NONE : sections[i].weft$tick(this.random.nextInt(ticks)) & 0xFFFF;
            touched += blocks[i].storage().getSize();
        }
        for (int i = 0; i < count; ++i) {
            touched += sections[i].states.get(Math.max(this.places[from + i], 0)).isRandomlyTicking() ? 1 : 0;
        }
        this.touched = touched;
    }

    static void verify(final TickTable table, final int row, final LevelChunk chunk, final int section, final int place) {
        final LevelChunkSection blocks = chunk.getSections()[section];
        Verify.check("tickplan.count", blocks.weft$ticks() == table.tickingBlocks(row, section),
            () -> chunk.getPos() + " section " + section + ": " + blocks.weft$ticks() + " instead of " + table.tickingBlocks(row, section));
        final BlockState state = blocks.states.get(Math.max(place, 0));
        Verify.check("tickplan.block", place != NONE && state.isRandomlyTicking(), () -> chunk.getPos() + " section " + section + ": " + state);
    }
}
