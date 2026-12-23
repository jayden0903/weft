package weft.area;

import java.util.List;
import javax.annotation.Nullable;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.LevelChunk;

/**
 * Which land of a level belongs to which {@link Area}. Every level has one, in {@code ServerLevel.weft$areas}. Changed only by the main thread:
 * land is added while a chunk becomes FULL, areas join only at the front of a tick. Any thread may ask.
 *
 * <p>For now all land of a level is one area, also land that is not loaded.</p>
 */
public final class AreaMap {

    private final ServerLevel level;
    private int lastId;
    private Area only;
    private List<Area> all;

    public AreaMap(final ServerLevel level) {
        this.level = level;
        this.only = this.create();
        this.all = List.of(this.only);
    }

    private Area create() {
        return new Area(this.level, ++this.lastId);
    }

    /** The area that a chunk belongs to, or null if nothing near it is loaded: then nobody can be there. */
    @Nullable
    public Area at(final int chunkX, final int chunkZ) {
        return this.only;
    }

    @Nullable
    public final Area at(final BlockPos pos) {
        return this.at(pos.getX() >> 4, pos.getZ() >> 4);
    }

    /** All areas of the level, those that took longest in the last tick first. The list does not change; at each front there can be another one. */
    public List<Area> all() {
        return this.all;
    }

    /** Whether the level is one area, so that nothing in it can be foreign to anything else in it. */
    public boolean isWhole() {
        return true;
    }

    // ---- where land and entities change

    /** A chunk became FULL: before anybody else can find it. Main thread. */
    public void added(final LevelChunk chunk) {
        chunk.weft$area = this.at(chunk.locX, chunk.locZ);
    }

    /** A chunk is not FULL any more: after nobody can find it. Main thread. */
    public void removed(final int chunkX, final int chunkZ) {
    }

    /** An entity is in the lookup of the level, in this chunk, or came into this chunk. By the thread that runs its turn, or the main thread. */
    public void placed(final Entity entity, final int chunkX, final int chunkZ) {
        final Area area = this.at(chunkX, chunkZ);
        if (entity.weft$area != area) {
            entity.weft$area = area;
        }
    }

    /** At the front of a tick, before any area runs: join and divide what has changed since the last one, sort. Main thread. */
    public void front() {
    }
}
