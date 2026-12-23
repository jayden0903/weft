package weft.state;

import alternate.current.wire.WireHandler;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.redstone.CollectingNeighborUpdater;

/**
 * The work that a changed block makes for its neighbours: a stack that is worked off before the change returns, and what Alternate Current remembers of a net of wires.
 * In Paper each level has one of them. Two turns at the same time would put their neighbours on the same stack, so each has its own while the tables are {@link Shared}. The
 * server thread uses that of the turn whose listeners it calls: what a listener changes comes after what the turn has begun, as in Paper.
 */
public final class Updates {

    public final CollectingNeighborUpdater neighbors;
    public final WireHandler wires;

    private Updates(final ServerLevel level, final int maxChained) {
        this.neighbors = new CollectingNeighborUpdater(level, maxChained);
        this.wires = new WireHandler(level);
    }

    /** Those of a level. As many as there are threads. */
    public static final class All {

        private final ServerLevel level;
        private final int maxChained;
        private final ConcurrentHashMap<TurnState, Updates> byTurn = new ConcurrentHashMap<>();

        public All(final ServerLevel level, final int maxChained) {
            this.level = level;
            this.maxChained = maxChained;
        }

        public Updates now() {
            final TurnState turn = TurnState.now();
            final Updates known = this.byTurn.get(turn);
            return known != null ? known : this.byTurn.computeIfAbsent(turn, key -> new Updates(this.level, this.maxChained));
        }
    }
}
