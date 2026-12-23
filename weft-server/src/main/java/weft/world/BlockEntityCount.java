package weft.world;

import ca.spottedleaf.moonrise.common.list.ReferenceList;
import ca.spottedleaf.moonrise.common.util.TickThread;
import ca.spottedleaf.moonrise.patches.chunk_system.scheduling.ChunkHolderManager;
import net.minecraft.server.level.ServerChunkCache;
import net.minecraft.server.level.ServerLevel;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * {@code World.getTileEntityCount()}: Paper copies the list of all chunk holders and asks each whether its chunk ticks. The level has a
 * list of the chunks that do.
 */
public final class BlockEntityCount {

    public static final Switch SWITCH = Switch.of("tilecount", true);

    private BlockEntityCount() {
    }

    /** -1 if Paper's way has to be used: on other threads, and while the status of a chunk changes, which the list follows a little later. */
    public static int of(final ServerLevel level) {
        final ChunkHolderManager holders = level.moonrise$getChunkTaskScheduler().chunkHolderManager;
        if (!SWITCH.on() || !TickThread.isTickThread() || holders.weft$statusChangesBegun != holders.weft$statusChangesDone) {
            return -1;
        }
        final ReferenceList<ServerChunkCache.ChunkAndHolder> chunks = level.moonrise$getTickingChunks();
        final ServerChunkCache.ChunkAndHolder[] raw = chunks.getRawDataUnchecked();
        int count = 0;
        for (int i = 0, size = chunks.size(); i < size; ++i) {
            count += raw[i].chunk().blockEntities.size();
        }
        if (Weft.VERIFY) {
            final int found = count;
            final int original = level.getWorld().weft$tileEntityCount();
            Verify.check("tilecount", found == original, () -> found + " and " + original);
        }
        return count;
    }
}
