package weft.save;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.locks.Condition;
import java.util.concurrent.locks.ReentrantLock;
import org.jspecify.annotations.Nullable;
import weft.Switch;

/**
 * Asks the disk to confirm the data files of players after they have got their names, on a thread of its own.
 *
 * <p>Paper opens the new file with SYNC, and only when the disk has confirmed every write the file gets its name. A disk that is busy with chunks, as it is when many players have
 * just left, takes up to half a second for that, and the leave waits for it, because whoever kicks a player may look at his file in the next line. For that the file only has to
 * be there, and it is as soon as it is written and renamed.</p>
 *
 * <p>What the confirmation is for, a computer that loses its power, stays as safe as on Paper: until the new file is confirmed the one before it is there as {@code .dat_old}, and
 * the server reads that one if the new one is damaged. The one before was confirmed itself: no file is replaced while its own confirmation is still to come ({@link #settle}).
 * If the disk refuses it, the next save takes the place of that file and leaves the {@code .dat_old} alone, so there is always one that the disk has confirmed.
 * A server that is killed loses less than before, as the system has the whole file already.</p>
 *
 * <p>Not on Windows, where a file that is still open can not be deleted and made again at once.</p>
 */
public final class DiskConfirm {

    private static final Switch SWITCH = Switch.of("saves.confirmlater", true);
    private static final boolean WINDOWS = System.getProperty("os.name").toLowerCase(Locale.ROOT).contains("windows");
    /** Open files. Who has one more waits. */
    private static final int MOST = 128;

    private record Open(Path path, String name, FileChannel file) {
    }

    private static final ReentrantLock LOCK = new ReentrantLock();
    private static final Condition CHANGED = LOCK.newCondition();
    // all under the lock
    /** Has room for all from the beginning, so that it never needs memory when the count in {@link #OPEN} is raised already. */
    private static final ArrayDeque<Open> QUEUE = new ArrayDeque<>(MOST);
    /** How many confirmations of a file are still to come. */
    private static final Map<Path, Integer> OPEN = new HashMap<>();
    /** Files that the disk did not confirm. */
    private static final Set<Path> DOUBTFUL = new HashSet<>();
    @Nullable
    private static Thread thread;

    private DiskConfirm() {
    }

    static boolean isOn() {
        return SWITCH.on() && !WINDOWS;
    }

    /** Writes the new file and leaves it open for {@link #later}. */
    static FileChannel write(final Path path, final byte[] bytes, final int length) throws IOException {
        final FileChannel file = FileChannel.open(path, StandardOpenOption.WRITE, StandardOpenOption.CREATE, StandardOpenOption.TRUNCATE_EXISTING);
        try {
            final ByteBuffer buffer = ByteBuffer.wrap(bytes, 0, length);
            while (buffer.hasRemaining()) {
                file.write(buffer);
            }
            return file;
        } catch (final Throwable thr) {
            file.close();
            throw thr;
        }
    }

    /**
     * Before the file is replaced by the next one, and so becomes the old one that the server falls back to.
     *
     * @return false if the disk did not confirm it: then it must not become the old one
     */
    static boolean settle(final Path path) {
        LOCK.lock();
        try {
            while (OPEN.containsKey(path)) {
                CHANGED.awaitUninterruptibly();
            }
            return !DOUBTFUL.contains(path);
        } finally {
            LOCK.unlock();
        }
    }

    /** Somebody else has written the file, and the disk has confirmed it before it got its name. */
    public static void replaced(final Path path) {
        LOCK.lock();
        try {
            DOUBTFUL.remove(path);
        } finally {
            LOCK.unlock();
        }
    }

    /** The file has got its name. It is closed when the disk has it. */
    static void later(final Path path, final String name, final FileChannel file) {
        final Open open = new Open(path, name, file);
        LOCK.lock();
        try {
            while (OPEN.size() >= MOST) {
                CHANGED.awaitUninterruptibly();
            }
            if (thread == null) {
                final Thread made = new Thread(DiskConfirm::run, "Weft Disk Confirmations");
                made.setDaemon(true); // the server waits for it at its end
                made.start();
                thread = made;
            }
            OPEN.merge(path, 1, Integer::sum);
            QUEUE.add(open);
            CHANGED.signalAll();
            return;
        } catch (final OutOfMemoryError e) { // unable to create native thread
            // right here then
        } finally {
            LOCK.unlock();
        }
        confirm(open);
    }

    private static void run() {
        while (true) {
            final Open next;
            LOCK.lock();
            try {
                while (QUEUE.isEmpty()) {
                    CHANGED.awaitUninterruptibly();
                }
                next = QUEUE.remove();
            } finally {
                LOCK.unlock();
            }
            try {
                confirm(next);
            } catch (final Throwable ignored) { // no memory to report it: whoever waits for the file goes on
            }
            LOCK.lock();
            try {
                OPEN.computeIfPresent(next.path, (path, count) -> count == 1 ? null : count - 1);
                CHANGED.signalAll();
            } finally {
                LOCK.unlock();
            }
        }
    }

    private static void confirm(final Open open) {
        try (FileChannel file = open.file) {
            file.force(true);
            replaced(open.path);
        } catch (final Throwable thr) {
            LOCK.lock();
            try {
                DOUBTFUL.add(open.path);
            } finally {
                LOCK.unlock();
            }
            LogUtils.getLogger().warn("The disk did not confirm the player data of {}", open.name, thr);
        }
    }

    /** Before the server says that everything is saved. */
    static void awaitAll() {
        LOCK.lock();
        try {
            while (!OPEN.isEmpty()) {
                CHANGED.awaitUninterruptibly();
            }
        } finally {
            LOCK.unlock();
        }
    }
}
