package weft.save;

import ca.spottedleaf.concurrentutil.completable.CallbackCompletable;
import ca.spottedleaf.concurrentutil.executor.PrioritisedExecutor;
import ca.spottedleaf.moonrise.common.util.TickThread;
import com.mojang.logging.LogUtils;
import java.lang.invoke.VarHandle;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.level.chunk.storage.SerializableChunkData;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import weft.Switch;
import weft.world.LentSection;

/**
 * The way of a chunk to its file. When many players leave at once, all the chunks around them go at once, and in Paper nothing asks whether the
 * threads that write can follow: tens of thousands of chunks wait as copies, as NBT and as both, until the heap is full.
 *
 * <p>Here a chunk that is unloaded is written once ({@link #once}; Paper gives the same data to the file twice), the thread that makes the NBT also packs it, so
 * that no finished NBT waits for it, what the NBT was made of is dropped at once ({@link Pack}), and {@link #unloads} starts no more unloads while a
 * fixed number of bytes is on the way. A chunk that has to wait for its unload stays what it is, in the queue where Paper has it too: it needs no
 * more memory than before the players left, and who comes back gets it from there.</p>
 */
public final class SaveFlow {

    /**
     * The same data in the files. What differs with the gate, and only while the threads that write are behind, is when: a chunk that nobody needs is unloaded
     * some ticks later, and so is one saved that is in use. A villager without offers draws them when it is saved, so its random numbers come later then too.
     */
    private static final Switch ONCE = Switch.of("saveonce", true);
    private static final Switch ONE_GO = Switch.of("saveonego", true);
    private static final Switch GATE = Switch.of("savegate", true);

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long MB = 1L << 20;
    /** The threads need some hundred chunks from one tick to the next, more than that only waits. */
    public static final long MOST = Long.getLong("weft.save.mb", Math.clamp(Runtime.getRuntime().maxMemory() / MB / 64L, 32L, 128L)) * MB;
    /** More than nearly all chunks need. Only says how many chunks are begun before the bytes are looked at again. */
    private static final long CHUNK = 160L << 10;
    /** The objects of one write that are not data. */
    private static final long TASK = 1L << 10;
    /** As many as Paper unloads at least, however long that takes. */
    private static final int LEAST = 50;
    private static final long TICK_NANOS = (long)(Double.parseDouble(System.getProperty("weft.unload.ms", "5")) * 1.0E6);
    private static final long STUCK_NANOS = TimeUnit.SECONDS.toNanos(30L);

    private static final AtomicLong BYTES = new AtomicLong();

    // main thread, like the unloads
    private static double nanosPerChunk = 50_000.0;
    private static long lastBytes;
    private static long lastMove;

    private SaveFlow() {
    }

    /** What one write holds in memory until the file has it. */
    public static final class Load {

        private static final VarHandle BYTES_LEFT = ca.spottedleaf.concurrentutil.util.ConcurrentUtil.getVarHandle(Load.class, "bytes", long.class);

        private volatile long bytes;
        /** The write of the same chunk before this one. They all go together. Under the lock of the table that has the tasks. */
        private @Nullable Load before;
        private @Nullable Thread packer;
        private PrioritisedExecutor.@Nullable PrioritisedTask pack;

        private Load(final long bytes) {
            this.bytes = bytes;
            BYTES.getAndAdd(bytes);
        }

        public Load after(final @Nullable Load before) {
            this.before = before;
            return this;
        }

        private void gone() {
            final long left = (long)BYTES_LEFT.getAndSet(this, 0L);
            if (left != 0L) {
                BYTES.getAndAdd(-left);
            }
        }

        public static void gone(final @Nullable Load last) {
            for (Load load = last; load != null; load = load.before) {
                load.gone();
            }
        }

        /** By whoever has just completed the NBT: true if this thread packs it itself in a moment. */
        public boolean packsNow(final PrioritisedExecutor.PrioritisedTask task) {
            if (this.packer != Thread.currentThread()) {
                return false;
            }
            this.pack = task;
            return true;
        }
    }

    public static Load load(final @Nullable CompoundTag tag) {
        return new Load(TASK + (tag == null ? 0L : tag.sizeInBytes()));
    }

    public static Load load(final SerializableChunkData chunk) {
        long bytes = TASK;
        for (final SerializableChunkData.SectionData section : chunk.sectionData()) {
            bytes += section.weft$bytes();
        }
        for (final long[] heights : chunk.heightmaps().values()) {
            bytes += (long)heights.length << 3;
        }
        return new Load(bytes + bytes(chunk.blockEntities()) + bytes(chunk.entities()) + chunk.structureData().sizeInBytes());
    }

    private static long bytes(final List<CompoundTag> tags) {
        long bytes = 0L;
        for (int i = 0, len = tags.size(); i < len; ++i) {
            bytes += tags.get(i).sizeInBytes();
        }
        return bytes;
    }

    /** Whether the data of an unloaded chunk is on its way already when its NBT is ready. */
    public static boolean once() {
        return ONCE.on();
    }

    /**
     * Makes the NBT of a chunk. The task that runs this is kept until the file is written, so this lets go of the chunk's data first.
     */
    public static final class Pack implements Runnable {

        private @Nullable SerializableChunkData chunk;
        private @Nullable SerializableChunkData before; // both only to compare, see LentSection.write
        private @Nullable SerializableChunkData after;
        private final Load load;
        private final CallbackCompletable<CompoundTag> completable;
        private final @Nullable Consumer<CompoundTag> then;

        public Pack(
            final SerializableChunkData chunk, final @Nullable SerializableChunkData before, final @Nullable SerializableChunkData after, final Load load,
            final CallbackCompletable<CompoundTag> completable, final @Nullable Consumer<CompoundTag> then
        ) {
            this.chunk = chunk;
            this.before = before;
            this.after = after;
            this.load = load;
            this.completable = completable;
            this.then = then;
        }

        @Override
        public void run() {
            final CompoundTag data;
            try {
                data = this.write();
            } catch (final Throwable thr) {
                this.load.gone(); // nobody will write it
                throw thr;
            }

            final Load load = this.load;
            if (ONE_GO.on() && !TickThread.isTickThread()) {
                load.packer = Thread.currentThread();
            }
            try {
                // whoever waits for the chunk gets it before it is packed
                this.completable.complete(data);
                if (this.then != null) {
                    this.then.accept(data);
                }
            } finally {
                load.packer = null;
                final PrioritisedExecutor.PrioritisedTask pack = load.pack;
                if (pack != null) {
                    load.pack = null;
                    pack.execute();
                }
            }
        }

        private CompoundTag write() {
            final SerializableChunkData chunk = this.chunk;
            final SerializableChunkData before = this.before;
            final SerializableChunkData after = this.after;
            this.chunk = null;
            this.before = null;
            this.after = null;
            return LentSection.write(chunk, before, after);
        }
    }

    public static long bytes() {
        return BYTES.get();
    }

    /** For what can also be saved later. */
    public static boolean full() {
        return GATE.on() && BYTES.get() >= MOST;
    }

    /**
     * How many chunks are unloaded in this tick.
     *
     * @param paper what Paper does: 5 % of those that wait, and at least 50
     */
    public static int unloads(final int paper) {
        if (!GATE.on()) {
            return paper;
        }
        final long bytes = BYTES.get();
        if (bytes < MOST) {
            lastBytes = bytes;
            lastMove = 0L;
            final int inTime = Math.max(LEAST, (int)Math.min(paper, TICK_NANOS / nanosPerChunk));
            return (int)Math.min(Math.min(paper, inTime), 1L + (MOST - bytes) / CHUNK);
        }
        // the disk is behind
        final long now = System.nanoTime();
        if (bytes != lastBytes || lastMove == 0L) {
            lastBytes = bytes;
            lastMove = now;
        } else if (now - lastMove > STUCK_NANOS) {
            LOGGER.warn("{} MB of chunks wait for the disk and none was written for {} s, unloading goes on without waiting", bytes / MB, STUCK_NANOS / 1_000_000_000L);
            lastMove = now;
            return Math.min(paper, LEAST);
        }
        return 0;
    }

    public static void unloaded(final int chunks, final long nanos) {
        if (chunks != 0) {
            nanosPerChunk += ((double)nanos / chunks - nanosPerChunk) * Math.min(0.5, chunks / 200.0);
        }
    }
}
