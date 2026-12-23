package weft.entity;

import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.state.BlockState;
import weft.Switch;

/**
 * The blocks around a fluid that spreads, for {@code FlowingFluid.weft$slopeDistance}. Paper follows every path of up to
 * four steps and keeps the blocks in two hash maps. The shortest path is also found when every block is only entered once.
 * Nothing in here outlives one {@code getSpread}, in which no block changes and no event is called.
 */
public final class SlopeGrid {

    public static final Switch SWITCH = Switch.of("fluidtick", true);

    /** The longest path is one step to the neighbour and four from there. */
    public static final int MAX_DISTANCE = 4;
    private static final int RADIUS = 1 + MAX_DISTANCE;
    private static final int SIZE = 2 * RADIUS + 1;

    private final BlockPos[] positions = new BlockPos[SIZE * SIZE];
    private final BlockState[] states = new BlockState[SIZE * SIZE];
    /** Answers of the fluid: 0 for not asked yet, 1 for yes, -1 for no. */
    public final byte[] canHold = new byte[SIZE * SIZE];
    public final byte[] isHole = new byte[SIZE * SIZE];
    private final int[] enteredBy = new int[SIZE * SIZE];
    private final int[] queue = new int[SIZE * SIZE];
    private int search;
    private int first;
    private int last;
    private final BlockPos origin;

    public SlopeGrid(final BlockPos origin) {
        this.origin = origin;
    }

    public void start(final Direction direction) {
        ++this.search;
        this.first = 0;
        this.last = 0;
        this.enter(this.neighbour(this.origin(), direction));
    }

    public int origin() {
        return SIZE * RADIUS + RADIUS;
    }

    public int neighbour(final int cell, final Direction direction) {
        return cell + direction.getStepZ() * SIZE + direction.getStepX();
    }

    /** Only once per search, see {@link #isEntered}. */
    public void enter(final int cell) {
        this.enteredBy[cell] = this.search;
        this.queue[this.last++] = cell;
    }

    public boolean isEntered(final int cell) {
        return this.enteredBy[cell] == this.search;
    }

    /** How many cells were entered, but not left yet. */
    public int waiting() {
        return this.last - this.first;
    }

    public int leaveNext() {
        return this.queue[this.first++];
    }

    public BlockPos pos(final int cell) {
        BlockPos pos = this.positions[cell];
        if (pos == null) {
            this.positions[cell] = pos = this.origin.offset(cell % SIZE - RADIUS, 0, cell / SIZE - RADIUS);
        }
        return pos;
    }

    /** Null if the chunk is not loaded. */
    @Nullable
    public BlockState state(final ServerLevel level, final int cell) {
        BlockState state = this.states[cell];
        if (state == null) {
            this.states[cell] = state = level.getBlockStateIfLoaded(this.pos(cell));
        }
        return state;
    }
}
