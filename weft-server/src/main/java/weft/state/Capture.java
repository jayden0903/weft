package weft.state;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.level.block.entity.BlockEntity;
import org.bukkit.craftbukkit.block.CraftBlockState;

/**
 * What a turn holds back until an event has been asked: the blocks of a placed item or a grown tree, the drops of a broken block. In Paper that is in public fields
 * of the level, and plugins use them too. They stay the place for everything that runs on the server thread. The turns of other threads have one of these in each level,
 * or a block placed in one area would keep all other areas from placing theirs.
 */
public final class Capture {

    private static final Capture NOTHING = new Capture(Collections.emptyMap(), Collections.emptyMap());

    public boolean tree;
    public boolean blocks;
    public boolean placeCancelled;
    public boolean poiPrevented;
    public final Map<BlockPos, CraftBlockState> states;
    public final Map<BlockPos, BlockEntity> blockEntities;
    @Nullable
    public List<ItemEntity> drops;

    private Capture(final Map<BlockPos, CraftBlockState> states, final Map<BlockPos, BlockEntity> blockEntities) {
        this.states = states;
        this.blockEntities = blockEntities;
    }

    /** All that turns of area threads capture in one level. */
    public static final class All {

        private final ConcurrentHashMap<TurnState, Capture> byTurn = new ConcurrentHashMap<>();

        /** @return null if the fields of the level count, because this is the server thread and not for a turn that captures something */
        @Nullable
        public Capture find() {
            final Capture own = this.byTurn.get(TurnState.now()); // for the server thread that of the turn whose listeners it calls
            return own != null || TurnState.onServerThread() ? own : NOTHING;
        }

        Capture make() {
            return this.byTurn.computeIfAbsent(TurnState.now(), turn -> new Capture(new LinkedHashMap<>(), new LinkedHashMap<>()));
        }
    }

    /** Before a turn captures something. The server thread uses the fields of the level. */
    public static boolean isOwn() {
        return Shared.isShared() && !TurnState.onServerThread();
    }

    /** For a level in which no area thread captures anything. */
    @Nullable
    public static Capture none() {
        return isOwn() ? NOTHING : null;
    }

    public static Capture of(final All all) {
        return all.make();
    }
}
