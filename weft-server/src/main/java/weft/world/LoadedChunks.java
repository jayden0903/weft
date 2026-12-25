package weft.world;

import java.util.Arrays;
import net.minecraft.server.level.FullChunkStatus;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.chunk.LevelChunk;
import org.bukkit.Chunk;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * {@code World.getLoadedChunks()} and {@code Chunk.getLoadLevel()}. Plugins that clean up or count ask for all chunks at once, 35,000 of them with 120 players who are spread out, and that
 * lies in one tick. Paper copies the list of all holders and goes from each to its chunk to learn a position that the holder knows as well.
 */
public final class LoadedChunks {

    public static final Switch SWITCH = Switch.of("loadedchunks", true);

    private static final Chunk.LoadLevel[] LEVELS = Chunk.LoadLevel.values();

    private LoadedChunks() {
    }

    /** The same chunks as in Paper, in the same order. */
    public static Chunk[] of(final ServerLevel level) {
        final Chunk[] chunks = level.moonrise$getChunkTaskScheduler().chunkHolderManager.weft$loadedChunks();
        if (Weft.VERIFY && ca.spottedleaf.moonrise.common.util.TickThread.isTickThread()) {
            final Chunk[] original = level.getWorld().weft$loadedChunks();
            Verify.check("loadedchunks", Arrays.equals(chunks, original), () -> chunks.length + " and " + original.length);
        }
        return chunks;
    }

    public static Chunk.LoadLevel level(final LevelChunk chunk) {
        final FullChunkStatus status = chunk.getFullStatus();
        return LEVELS[status.ordinal()];
    }
}
