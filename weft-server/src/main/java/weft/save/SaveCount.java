package weft.save;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.atomic.LongAdder;

/**
 * What saving costs, tick by tick: with {@code -Dweft.saves.log=<file>} and {@code -Dweft.timings=true} one line per tick goes to that file. Off otherwise, and then it costs nothing.
 * The clocks inside the server's own classes are only there while somebody measures; the ones of the writer stay.
 */
public final class SaveCount {

    public enum What {
        /** Chunks whose turn it was in the autosave, and those that had something to save. */
        CHUNKS_LOOKED_AT, CHUNKS,
        /** The whole of {@code ChunkHolderManager.autoSave}, and in it: copying the chunk, entities to NBT, points of interest. */
        AUTOSAVE_NS, COPY_NS, ENTITIES_NS, POI_NS, WITH_ENTITIES, ENTITIES,
        /** Players who were saved, for whatever reason, and the time that took whoever saved them. */
        PLAYERS, PLAYER_NS,
        /** Players who left: the whole of it, taking them out of the level, and in that: chunk maps and trackers. */
        LEAVES, LEAVE_NS, REMOVE_NS, STATUS_NS, UNTRACK_NS, TRACKERS,
        /** The time that somebody stood still for the writer of files, and how much of it was at the end of a leave. */
        WAIT_NS, SETTLE_NS,
        /** By the writer, so beside the tick. */
        WRITTEN, WRITE_NS
    }

    private static final String FILE = System.getProperty("weft.saves.log");
    public static final boolean ON = FILE != null;
    private static final LongAdder[] COUNT = new LongAdder[What.values().length];
    private static final StringBuilder LINES = new StringBuilder();
    private static int ticks;

    static {
        for (int i = 0; i < COUNT.length; ++i) {
            COUNT[i] = new LongAdder();
        }
        if (ON) {
            LINES.append("tick\ttick_ns");
            for (final What what : What.values()) {
                LINES.append('\t').append(what.name().toLowerCase(java.util.Locale.ROOT));
            }
            LINES.append('\n');
        }
    }

    private SaveCount() {
    }

    public static long start() {
        return ON ? System.nanoTime() : 0L;
    }

    public static void end(final What what, final long start) {
        if (ON) {
            COUNT[what.ordinal()].add(System.nanoTime() - start);
        }
    }

    public static void add(final What what, final long count) {
        if (ON) {
            COUNT[what.ordinal()].add(count);
        }
    }

    /** Server thread. What happened between two ticks belongs to the later one. */
    public static void endTick(final long took) {
        if (!ON) {
            return;
        }
        LINES.append(++ticks).append('\t').append(took);
        for (final LongAdder count : COUNT) {
            LINES.append('\t').append(count.sumThenReset());
        }
        LINES.append('\n');
        if (ticks % 200 == 0) {
            final byte[] text = LINES.toString().getBytes(StandardCharsets.UTF_8);
            LINES.setLength(0);
            Thread.ofVirtual().start(() -> {
                try {
                    Files.write(Path.of(FILE), text, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                } catch (final IOException e) {
                    com.mojang.logging.LogUtils.getLogger().warn("Could not write {}", FILE, e);
                }
            });
        }
    }
}
