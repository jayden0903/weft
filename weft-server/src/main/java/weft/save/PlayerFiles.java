package weft.save;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import net.minecraft.server.PlayerAdvancements;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.stats.ServerStatsCounter;
import net.minecraft.world.level.storage.PlayerDataStorage;
import org.bukkit.Bukkit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import weft.Switch;

/**
 * Writes the files of players (data, statistics, advancements) on a thread of its own. Whoever saves a player only takes down what is to be written: the data as bytes, numbers
 * and times of the other two as copies, nothing that anybody can change afterwards. Compressing, text and disk (which has to confirm every write of the data) are left to the writer.
 *
 * <p><b>Order.</b> There is one writer, and it works in the order of the saves. Everything in the server that reads such a file waits for the writes of that file that are still to
 * come ({@link #await}), and so does everything that writes it itself.</p>
 *
 * <p><b>Plugins</b> that go through the server wait like that too. Those that open the files themselves are kept right in two ways:</p>
 * <ul>
 *   <li>A plugin that names one of the folders in its classes ({@link FileReaders}): from then on files of that kind are written at once by whoever saves, as in Paper.</li>
 *   <li>The others, whose paths come from a script or a configuration: what a leaving player has left behind is in its files before {@code PlayerList.remove} returns
 *   ({@link #left}). That the disk confirms them is not waited for ({@link DiskConfirm}). Whoever kicks a player finds his files, and may delete or replace them, in the next line, as in Paper. Only a listener that is called inside of the leave,
 *   after the save (dismounting, the entity removed from the world), could still see the older file.</li>
 * </ul>
 *
 * <p>The server ends after everything is written. If it is killed, what the writer had not finished is lost, that is the last few milliseconds; the data file is replaced in one go,
 * as in Paper, so it is the older one then and never half of one.</p>
 */
public final class PlayerFiles {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Switch SWITCH = Switch.of("saves.writer", true);
    /** A disk that hangs must not fill the memory: whoever has more to save waits then. */
    private static final int MOST_WAITING = 256;

    /** What there is to write. {@link #ordinal} is its bit in {@link FileReaders#kinds}. */
    public enum Kind {
        DATA, STATISTICS, ADVANCEMENTS
    }

    /** One file. */
    public interface Write {
        Path path();

        /** Reports its own errors, as the original does. */
        void write();
    }

    /** @param original how Paper writes the same, only asked for with {@link weft.Weft#VERIFY} */
    public static Write checked(final Write write, final String kind, final CheckedWrite.Original original) {
        if (!weft.Weft.VERIFY) {
            return write;
        }
        try {
            return new CheckedWrite(write, kind, CheckedWrite.bytes(original));
        } catch (final IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final Condition WORK = LOCK.newCondition();
    private static final Condition DONE = LOCK.newCondition();
    // all under the lock
    private static final ArrayDeque<Given> QUEUE = new ArrayDeque<>();
    /** The number of the last write of each file that is not done. */
    private static final Map<Path, Long> LAST = new HashMap<>();
    @Nullable
    private static Thread writer;

    /** How many writes there were and how many are done. Written under the lock; if they are equal nobody has to wait. */
    private static volatile long given;
    private static volatile long done;

    /** All that the writer needs after a write is made here already: whatever happened in it, those who wait go on. */
    private record Given(Write write, Path path, Long number) {
    }

    private PlayerFiles() {
    }

    /**
     * Saves the player like the rest of {@code PlayerList.save}, but does not wait for the disk.
     *
     * @return false if the caller has to do it the old way
     */
    public static boolean save(final PlayerDataStorage storage, final ServerPlayer player) {
        if (!SWITCH.on()) {
            return false;
        }
        final int now = FileReaders.kinds();
        // A plugin's own storage may put the data somewhere else.
        if (storage.getClass() != PlayerDataStorage.class || is(now, Kind.DATA)) {
            storage.save(player);
        } else {
            give(storage.weft$take(player));
        }
        final ServerStatsCounter statistics = player.getStats();
        if (statistics != null) {
            if (statistics.getClass() != ServerStatsCounter.class || is(now, Kind.STATISTICS)) {
                statistics.save();
            } else {
                give(statistics.weft$take());
            }
        }
        final PlayerAdvancements advancements = player.getAdvancements();
        if (advancements != null) {
            if (advancements.getClass() != PlayerAdvancements.class || is(now, Kind.ADVANCEMENTS)) {
                advancements.save();
            } else {
                give(advancements.weft$take());
            }
        }
        return true;
    }

    private static boolean is(final int kinds, final Kind kind) {
        return (kinds & 1 << kind.ordinal()) != 0;
    }

    /** @param write null if there is nothing to write */
    static void give(@Nullable final Write write) {
        if (write == null) {
            return;
        }
        if (!hasWriter()) {
            write.write();
            return;
        }
        LOCK.lock();
        try {
            if (QUEUE.size() >= MOST_WAITING) {
                final long start = SaveCount.start();
                while (QUEUE.size() >= MOST_WAITING) {
                    DONE.awaitUninterruptibly();
                }
                SaveCount.end(SaveCount.What.WAIT_NS, start);
            }
            final Given next = new Given(write, write.path(), given + 1);
            LAST.put(next.path, next.number);
            QUEUE.add(next);
            given = next.number;
            WORK.signal();
        } finally {
            LOCK.unlock();
        }
    }

    /** @return false if the system has no thread left: then whoever saves writes himself, and the next one tries again */
    private static boolean hasWriter() {
        LOCK.lock();
        try {
            if (writer == null) {
                final Thread thread = new Thread(PlayerFiles::run, "Weft Player Files");
                thread.setDaemon(true); // the server waits for it at its end
                thread.start();
                writer = thread;
            }
            return true;
        } catch (final OutOfMemoryError e) { // unable to create native thread
            return false;
        } finally {
            LOCK.unlock();
        }
    }

    private static void run() {
        while (true) {
            final Given next;
            LOCK.lock();
            try {
                while (QUEUE.isEmpty()) {
                    WORK.awaitUninterruptibly();
                }
                next = QUEUE.remove();
            } finally {
                LOCK.unlock();
            }
            final long start = SaveCount.start();
            try {
                next.write.write();
            } catch (final Throwable thr) {
                try {
                    LOGGER.error("Failed to write {}", next.path, thr);
                } catch (final Throwable ignored) { // no memory for that either
                }
            }
            SaveCount.end(SaveCount.What.WRITE_NS, start);
            SaveCount.add(SaveCount.What.WRITTEN, 1);
            LOCK.lock();
            try {
                done = next.number;
                LAST.remove(next.path, next.number);
                DONE.signalAll();
            } finally {
                LOCK.unlock();
            }
        }
    }

    /** Before the file is read, written or replaced: what was saved before is there. Any thread. */
    public static void await(final Path path) {
        if (done == given || Thread.currentThread() == writer) {
            return;
        }
        LOCK.lock();
        try {
            final Long last = LAST.get(path);
            if (last != null) {
                awaitUntil(last);
            }
        } finally {
            LOCK.unlock();
        }
    }

    /** The same for all files: before the server says that everything is saved. The disk has confirmed them too. Any thread. */
    public static void awaitAll() {
        awaitThere();
        if (Thread.currentThread() != writer) {
            DiskConfirm.awaitAll();
        }
    }

    /** All files are there for everybody who looks: before somebody looks at a whole folder. Any thread. */
    public static void awaitThere() {
        final long until = given;
        if (done >= until || Thread.currentThread() == writer) {
            return;
        }
        LOCK.lock();
        try {
            awaitUntil(until);
        } finally {
            LOCK.unlock();
        }
    }

    private static void awaitUntil(final long number) {
        if (done >= number) {
            return;
        }
        final long start = SaveCount.start();
        while (done < number) {
            DONE.awaitUninterruptibly();
        }
        SaveCount.end(SaveCount.What.WAIT_NS, start);
    }

    /** The end of a leave: see the description of the class. While the server took the player out of the level, the writer has done most of it. */
    public static void left() {
        if (done >= given || Bukkit.getPluginManager().getPlugins().length == 0) {
            return;
        }
        final long start = SaveCount.start();
        awaitThere();
        SaveCount.end(SaveCount.What.SETTLE_NS, start);
    }
}
