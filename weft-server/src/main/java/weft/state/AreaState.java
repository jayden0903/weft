package weft.state;

import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.pathfinder.PathTypeCache;
import weft.ai.NavIndex;
import weft.entity.PlayerIndex;

/**
 * What an area has for itself where Paper has one thing for the whole level: caches and lists that every turn writes to. They would be slow or wrong if two
 * threads used them, and none of them says anything about places far away.
 *
 * <p>A thread that runs an area sets {@link TurnState#area}. Belongs to that thread, and to the server thread while the area is at rest.</p>
 */
public final class AreaState {

    /** Which area a chunk belongs to. */
    public interface Finder {

        /** @return null if the chunk is in no area */
        @Nullable
        AreaState at(int chunkX, int chunkZ);
    }

    public final ServerLevel level;
    /** The players: where the own ones are now, and where the others were at the front. See {@link PlayerIndex}. */
    @Nullable
    public PlayerIndex.Slots players;
    /** The navigations of the mobs here. Null if the level has no index. */
    @Nullable
    public final NavIndex navigations;
    public final boolean ownsNavigations;
    @Nullable
    private PathTypeCache pathTypes;

    public AreaState(final ServerLevel level) {
        this(level, true);
    }

    /** @param ownNavigations false if it is the only area of the level, which then uses the index of the level */
    public AreaState(final ServerLevel level, final boolean ownNavigations) {
        this.level = level;
        this.navigations = ownNavigations ? level.weft$newNavIndex() : null;
        this.ownsNavigations = this.navigations != null;
    }

    /** That of the turn that runs on this thread. For the server thread that of the turn whose listeners it calls. Null outside of areas and for another level. */
    @Nullable
    public static AreaState now(final ServerLevel level) {
        final AreaState area = TurnState.now().area;
        return area != null && area.level == level ? area : null;
    }

    /** To which area a change at this position has to be told: a listener can also change blocks of another area, once it is at rest. */
    @Nullable
    public static AreaState at(final ServerLevel level, final int chunkX, final int chunkZ) {
        final Finder finder = level.weft$areaAt;
        if (finder != null && (!Shared.isShared() || TurnState.onServerThread())) {
            return finder.at(chunkX, chunkZ);
        }
        return now(level);
    }

    public PathTypeCache pathTypes() {
        PathTypeCache cache = this.pathTypes;
        if (cache == null) {
            this.pathTypes = cache = new PathTypeCache();
        }
        return cache;
    }

    /** A block was changed. */
    public void changed(final BlockPos pos) {
        if (this.pathTypes != null) {
            this.pathTypes.invalidate(pos);
        }
    }

    /** The area got chunks that belonged to another area or to none. Nobody has told it which blocks changed there meanwhile. */
    public void landChanged() {
        this.pathTypes = null;
    }
}
