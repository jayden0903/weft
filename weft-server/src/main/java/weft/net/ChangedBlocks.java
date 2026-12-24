package weft.net;

import java.util.Set;
import javax.annotation.Nullable;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.world.level.chunk.LevelChunk;
import weft.Switch;
import weft.area.Area;
import weft.area.Beside;
import weft.area.Crew;
import weft.area.Here;

/**
 * What has changed in the chunks of a crowded area, blocks and light, made into packets by several threads ({@code crowd.broadcast}): each chunk is a piece, because it takes about 10 us with 400 players. The random ticks and the spawning are
 * over then, the other threads are busy with the tracker, and nothing changes until both are done.
 *
 * <p>The packets go out in the order in which one thread would have sent them, before those of the tracker ({@link TapeStrips#BLOCKS}). Block entities are asked by the main thread, at their place in
 * that order: they can be of a plugin's class, and one that is missing is made then.</p>
 */
public final class ChangedBlocks extends Beside {

    /** Off: the main thread makes them, one chunk after the other. */
    private static final Switch SWITCH = Switch.of("crowd.broadcast", true);
    /** Fewer are done by the main thread at once. */
    private static final int LEAST = 3;

    // main thread
    @Nullable
    private static ChangedBlocks current;
    // for the log
    private static long passes;
    private static long chunks;

    private static final class One extends Piece {

        private final int place;
        private final ChunkHolder holder;

        private One(final int place, final ChunkHolder holder) {
            this.place = place;
            this.holder = holder;
        }

        @Override
        protected void run(final int slot) {
            final Here here = Here.now();
            final TapeStrip before = here.turn.strip;
            final TapeStrip strip = TapeStrips.BLOCKS.strip(slot);
            here.turn.strip = strip;
            strip.begin(this.place);
            try {
                broadcast(this.holder);
            } finally {
                TapeStrips.BLOCKS.ends(strip, this.place);
                here.turn.strip = before;
            }
        }
    }

    private ChangedBlocks(final Area area, final int pieces) {
        super(area, pieces);
    }

    /**
     * Main thread, which runs the area, when its chunks have had their tick. {@link #end} has to follow.
     *
     * @return false if the caller has to do it
     */
    public static boolean begin(final Area area, final Set<ChunkHolder> changed) {
        final int size = changed.size();
        if (size < LEAST || !area.crowded || !SWITCH.on() || !TrackerPass.isBeside(area) || current != null) {
            return false;
        }
        if (!TapeStrips.BLOCKS.start(area.level, Crew.teamSize(), size)) {
            return false;
        }
        final ChangedBlocks pass = new ChangedBlocks(area, size);
        int place = 0;
        for (final ChunkHolder holder : changed) {
            pass.add(new One(place++, holder));
        }
        pass.close();
        current = pass;
        Crew.beside(pass); // if there are other pieces, the main thread does all of these
        ++passes;
        chunks += size;
        return true;
    }

    /** The main thread does what nobody has begun with. */
    static void help() {
        if (current != null) {
            current.takePart();
        }
    }

    /** Before the packets of the tracker go out. Main thread. */
    static void end() {
        final ChangedBlocks pass = current;
        if (pass == null) {
            return;
        }
        current = null;
        try {
            pass.finish();
        } finally {
            pass.leave();
            TapeStrips.BLOCKS.send();
        }
    }

    /** See {@link ChunkSends#stop}. */
    static void stop() {
        final ChangedBlocks pass = current;
        if (pass != null) {
            current = null;
            pass.leave();
        }
    }

    static boolean isWaiting() {
        return current != null;
    }

    public static void broadcast(final ChunkHolder holder) {
        final LevelChunk chunk = holder.getChunkToSend();
        if (chunk != null) {
            holder.broadcastChanges(chunk);
        }
    }

    static String report() {
        return "changed chunks beside the tracker: " + passes + " passes with " + chunks;
    }
}
