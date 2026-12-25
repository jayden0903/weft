package weft.worldgen;

import com.sun.jna.NativeLibrary;
import java.util.Locale;
import weft.Switch;

/** Switches and small helpers of the way a chunk takes through the threads. */
public final class GenPipe {

    /** Noise, surface and carvers of a chunk in one go on one thread, and the working memory of the noise is dropped after them. */
    public static final Switch RUN = Switch.of("gen.run", true);
    /** Features and light on as many threads as there are, each with its own neighbourhood (the queue keeps them apart). */
    public static final Switch PARALLEL = Switch.of("gen.parallel", true);
    /** The main thread is woken for finished chunks between two ticks, and hands out the next ones at once. */
    public static final Switch WAKE = Switch.of("gen.wake", true);
    /** Generation threads get less of a busy processor than the tick. */
    public static final Switch NICE = Switch.of("gen.nice", true);
    /** How many chunks of a player may be under way at once: enough for all threads. */
    public static final Switch WINDOW = Switch.of("gen.window", true);

    /** Chunks around the generated ones that only know that no structure starts in them are not written to disk. */
    public static final Switch SKIP_SAVE = Switch.of("gen.skipsave", true);

    /** A palette that has outgrown its storage: every value looked up once instead of every block. */
    public static final Switch RESIZE = Switch.of("gen.resize", true);

    private static final int LINUX_NICE = Integer.getInteger("weft.gen.nicevalue", 10);
    private static final int MAC_QOS = Integer.getInteger("weft.gen.qos", 0x15); // default. "Utility" (0x11) means slower cores and a lower clock: 8 threads made 98 instead of 145 chunks per second
    private static final int MAC_RELATIVE = Integer.getInteger("weft.gen.qosrelative", -8); // within the class: the tick comes first
    private static final String OS = System.getProperty("os.name").toLowerCase(Locale.ROOT);
    private static final ThreadLocal<Boolean> KNOWN = new ThreadLocal<>();

    private GenPipe() {
    }

    /**
     * Around everything that is generated there are eight rings of chunks which only know that no structure starts in them. Paper packs and writes each of them, at least 4 KB in
     * the file, and reads it when the land goes on, which costs more than finding it out again. Nothing but its own steps can have written into such a chunk: neighbours place
     * blocks in chunks from the carvers on.
     */
    public static boolean notWorthSaving(final net.minecraft.world.level.chunk.ChunkAccess chunk) {
        if (!SKIP_SAVE.on() || chunk.getClass() != net.minecraft.world.level.chunk.ProtoChunk.class
            || chunk.getPersistedStatus().isOrAfter(net.minecraft.world.level.chunk.status.ChunkStatus.NOISE)
            || org.bukkit.event.world.AsyncStructureSpawnEvent.getHandlerList().getRegisteredListeners().length != 0) { // a plugin that has said no to a structure is not asked twice
            return false;
        }
        for (final net.minecraft.world.level.levelgen.structure.StructureStart start : chunk.getAllStarts().values()) {
            if (start.isValid()) {
                return false; // it counts how often it was found by a map
            }
        }
        return chunk.getBlendingData() == null && chunk.getBelowZeroRetrogen() == null && chunk.getUpgradeData().isEmpty() && !chunk.persistentDataContainer.dirty()
            && chunk.persistentDataContainer.isEmpty();
    }

    /** Called by a generation thread before a step. */
    public static void adopt() {
        if (NICE.on() && KNOWN.get() == null) {
            KNOWN.set(Boolean.TRUE);
            if (!ca.spottedleaf.moonrise.common.util.TickThread.isTickThread()) {
                lower();
            }
        }
    }

    /** Called by a generation thread that holds nothing. */
    public static void afterNoise() {
        GiveWay.rest();
    }

    /**
     * Java's own priorities do nothing on Linux and macOS unless the server runs as root with -XX:ThreadPriorityPolicy=1. Making itself less important is allowed to every
     * thread, though: on Linux with setpriority, which means the calling thread if it is given 0, on macOS with a quality of service class. On Windows Java's do work.
     */
    private static void lower() {
        try {
            if (OS.contains("linux")) {
                NativeLibrary.getProcess().getFunction("setpriority").invokeInt(new Object[] {0, 0, LINUX_NICE});
            } else if (OS.contains("mac")) {
                NativeLibrary.getProcess().getFunction("pthread_set_qos_class_self_np").invokeInt(new Object[] {MAC_QOS, MAC_RELATIVE});
            } else {
                Thread.currentThread().setPriority(Thread.NORM_PRIORITY - 2);
            }
        } catch (final Throwable ignored) {
            // no native access: as in Paper
        }
    }
}
