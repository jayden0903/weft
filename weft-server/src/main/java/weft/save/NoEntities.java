package weft.save;

import java.io.IOException;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.storage.RegionFile;
import org.jspecify.annotations.Nullable;
import ca.spottedleaf.moonrise.patches.chunk_system.level.ChunkSystemServerLevel;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * The first time a chunk without entities is saved, Paper has its entities deleted from the region file, through three queues, also if the file has
 * none. Most chunks have none. The thread that loads a chunk looks once whether the file has an entry for it, and if not there is nothing to delete.
 */
public final class NoEntities {

    /** Exact: the same bytes on disk. */
    private static final Switch SWITCH = Switch.of("noentitydelete", true);
    private static final CompoundTag NOTHING = new CompoundTag();

    private NoEntities() {
    }

    /** After the file had no entities for the chunk to give: a mark if it has no entry either, null if there is a damaged one or nobody knows. */
    public static @Nullable CompoundTag look(final ServerLevel level, final int chunkX, final int chunkZ) {
        if (!SWITCH.on()) {
            return null;
        }
        try {
            final RegionFile file = ((ChunkSystemServerLevel)level).moonrise$getEntityChunkDataController().getCache().moonrise$getRegionFileIfExists(chunkX, chunkZ);
            return file == null || !file.hasChunk(new ChunkPos(chunkX, chunkZ)) ? NOTHING : null;
        } catch (final IOException e) {
            return null;
        }
    }

    /** Only with the verify mode: Paper would have deleted now. */
    public static void check(final ServerLevel level, final int chunkX, final int chunkZ) {
        if (Weft.VERIFY) {
            Verify.check("noentitydelete", look(level, chunkX, chunkZ) == NOTHING, () -> "chunk " + chunkX + " " + chunkZ + " has entities in its file");
        }
    }

    public static boolean is(final @Nullable CompoundTag loaded) {
        return loaded == NOTHING;
    }
}
