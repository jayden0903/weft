package weft.world;

import net.minecraft.world.level.chunk.LevelChunk;
import weft.Switch;

/**
 * Some looks go slowly over all chunks, only to find what a plugin has changed without telling anyone: sections of its own, or blocks and biomes that it wrote
 * past the chunk. Such a plugin marks the chunk as not saved, or its change is lost when the chunk unloads. So the looks pass by the chunks that nobody has
 * marked since the last one. These are nearly all, and a look has to fetch every section of the chunk from memory.
 *
 * <p>Every eighth look is at all chunks, for a plugin that does forget the mark.</p>
 */
public final class Touched {

    /** Not a word about the world: only how soon such a change is found, and only without the mark. */
    private static final Switch SWITCH = Switch.of("touched", true);
    private static final int ALL = 8; // rounds

    private Touched() {
    }

    /**
     * Whether this look is at all chunks: in every eighth round, but not at the same time for all of them.
     *
     * @param round how often the looks have been around
     */
    public static boolean all(final int round, final int row) {
        return (round + row & ALL - 1) == 0 || !SWITCH.on();
    }

    static boolean forTicks(final LevelChunk chunk) {
        final boolean touched = chunk.weft$touchedForTicks;
        chunk.weft$touchedForTicks = false; // before the look, what changes during it counts for the next one
        return touched;
    }

    static boolean forStarts(final LevelChunk chunk) {
        final boolean touched = chunk.weft$touchedForStarts;
        chunk.weft$touchedForStarts = false;
        return touched;
    }

    static boolean forLive(final LevelChunk chunk) {
        final boolean touched = chunk.weft$touchedForLive;
        chunk.weft$touchedForLive = false;
        return touched;
    }

    public static boolean forSpawns(final LevelChunk chunk) {
        final boolean touched = chunk.weft$touchedForSpawns;
        chunk.weft$touchedForSpawns = false;
        return touched;
    }
}
