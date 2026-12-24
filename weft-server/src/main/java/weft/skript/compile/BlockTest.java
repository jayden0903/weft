package weft.skript.compile;

import it.unimi.dsi.fastutil.objects.Reference2BooleanOpenHashMap;
import net.minecraft.world.level.block.state.BlockState;

/**
 * "is a gold block" at one place in a script. Skript makes an item out of the block each time, which only depends on the
 * block's state, so the answer for a state is kept. Only for the main thread.
 */
public final class BlockTest {

    private static final int MOST = 256;

    /** What the script has there, a constant that nobody else holds. */
    public final Object with;
    public final Object relation;
    public final Object comparator;

    private BlockState last;
    private boolean answer;
    private final Reference2BooleanOpenHashMap<BlockState> known = new Reference2BooleanOpenHashMap<>();

    BlockTest(final Object with, final Object relation, final Object comparator) {
        this.with = with;
        this.relation = relation;
        this.comparator = comparator;
    }

    /** 1 or 0, or below zero if it has to be worked out. */
    public int known(final BlockState state) {
        if (state == this.last) {
            return this.answer ? 1 : 0;
        }
        if (!this.known.containsKey(state)) {
            return -1;
        }
        this.last = state;
        this.answer = this.known.getBoolean(state);
        return this.answer ? 1 : 0;
    }

    public void keep(final BlockState state, final boolean answer) {
        if (state.hasBlockEntity()) {
            return;
        }
        if (this.known.size() >= MOST) {
            this.known.clear();
        }
        this.known.put(state, answer);
        this.last = state;
        this.answer = answer;
    }
}
