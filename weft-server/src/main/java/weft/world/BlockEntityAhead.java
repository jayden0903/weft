package weft.world;

import java.util.Arrays;
import java.util.List;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.TickingBlockEntity;
import weft.Switch;

/**
 * Reads the memory of the next block entities before their turns. A turn starts with a chain of objects, and at the start of a tick
 * none of them is in the cache: the entry of the list, the ticker, the block entity, and what that keeps in an object of its own. One after
 * the other, each read waits for the one before. Here every link is read for a whole batch at once.
 *
 * <p>Reads only, and calls no method that a plugin can have replaced. Whatever changes until the turn is read again then.</p>
 */
final class BlockEntityAhead {

    static final Switch SWITCH = Switch.of("blockentityahead", true);

    private static final int BATCH = 16;

    private final TickingBlockEntity[] tickers = new TickingBlockEntity[BATCH];
    private final BlockEntity[] blockEntities = new BlockEntity[BATCH];
    private int size;
    /** Only written, so that the reads are not optimized away. */
    int sink;

    /** Forgets the last batch and says how many entries the next one can take. */
    int start() {
        this.size = 0;
        return BATCH;
    }

    void add(final List<TickingBlockEntity> tickers, final int position) {
        this.tickers[this.size++] = tickers.get(position);
    }

    void read() {
        int sum = 0;
        for (int i = 0; i < this.size; ++i) {
            this.tickers[i] = this.tickers[i].weft$target();
        }
        for (int i = 0; i < this.size; ++i) {
            this.blockEntities[i] = this.tickers[i].weft$blockEntity();
        }
        for (int i = 0; i < this.size; ++i) {
            final BlockEntity blockEntity = this.blockEntities[i];
            sum += blockEntity == null ? 0 : blockEntity.weft$readLines();
        }
        for (int i = 0; i < this.size; ++i) {
            final BlockEntity blockEntity = this.blockEntities[i];
            sum += blockEntity == null ? 0 : blockEntity.weft$readParts();
        }
        this.sink = sum;
        Arrays.fill(this.tickers, null);
        Arrays.fill(this.blockEntities, null);
    }
}
