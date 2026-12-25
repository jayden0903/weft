package weft.area;

import com.mojang.logging.LogUtils;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.lang.management.ThreadMXBean;
import java.util.Map;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;

/**
 * Looks once a second whether the threads of a tick wait for each other. By the rules of {@link weft.lane.Lane} that can not happen, but nobody knows every plugin: one that has put a list or a handler of its own
 * into the server has its code, and its locks, on the threads of the areas.
 *
 * <ul>
 * <li>One of them wants a lock that another one holds, and that one waits in the lane, or for areas and teams: it waits no longer, see {@link #mustGo}. The server thread goes on as if the others were at rest,
 * and the one it waited for nearly is: it stands at that lock. An area thread at a call throws an exception, and lets go of it. For the rest of this tick the order is not what it should be</li>
 * <li>All of them wait for ten seconds, and no code of a plugin runs on the server thread: {@link OneThread} from the next tick on</li>
 * <li>There is no next tick: whoever starts the server again gets one thread. The watchdog of the server ends this one as usual</li>
 * </ul>
 */
public final class Standstill extends Thread {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long LOOK_MILLIS = 1_000L;
    /** Looks. */
    private static final int LONG = Math.max(2, Integer.getInteger("weft.areas.standstill", 10));
    private static final int TOO_LONG = 4 * LONG;
    /** Whose code is not that of a plugin. */
    private static final String[] SERVER = {"java.", "javax.", "jdk.", "sun.", "com.sun.", "net.minecraft.", "weft.", "ca.spottedleaf.", "io.papermc.", "org.bukkit.", "org.spigotmc.", "com.destroystokyo.",
        "com.mojang.", "io.netty.", "it.unimi.", "org.slf4j.", "com.google."};

    @Nullable
    private static volatile Thread goes;

    private final ThreadMXBean threads = ManagementFactory.getThreadMXBean();
    private String before = "";

    private Standstill() {
        super("Weft standstill watcher");
        this.setDaemon(true);
    }

    static void watch() {
        if (OneThread.SWITCH.enabled()) {
            new Standstill().start();
        }
    }

    /** Whoever waits for another thread of the tick, and has done so for more than a moment, asks this: true, once, if the other one waits for him. */
    public static boolean mustGo() {
        if (goes != Thread.currentThread()) {
            return false;
        }
        goes = null;
        return true;
    }

    @Override
    public void run() {
        int tick = -1;
        int waits = 0;
        while (!Crew.isEmpty()) {
            try {
                sleep(LOOK_MILLIS);
            } catch (final InterruptedException e) {
                return;
            }
            if (MinecraftServer.currentTick != tick || !Areas.isRunning() && !weft.team.Team.isRunning()) {
                tick = MinecraftServer.currentTick;
                waits = 0;
                this.before = "";
                goes = null;
                continue;
            }
            try {
                waits = this.look() ? waits + 1 : 0;
                if (waits == LONG) {
                    LOGGER.error("[Weft] All threads of the tick have waited for {} seconds{}", waits, stacks());
                    OneThread.because("all threads waited for " + waits + " seconds", null);
                } else if (waits == TOO_LONG) {
                    OneThread.next();
                }
            } catch (final RuntimeException e) {
                LOGGER.warn("[Weft] The watcher of the threads has failed", e);
                return;
            }
        }
    }

    /** @return whether all of them wait */
    private boolean look() {
        final Thread[] all = all();
        final long[] ids = new long[all.length];
        final boolean[] waits = new boolean[all.length];
        boolean everybody = true;
        for (int i = 0; i < all.length; ++i) {
            ids[i] = all[i].threadId();
            waits[i] = waits(all[i], i == 0);
            everybody &= waits[i];
        }
        final ThreadInfo[] infos = this.threads.getThreadInfo(ids, 0);
        String found = "";
        for (int i = 0; i < infos.length && found.isEmpty(); ++i) {
            final int holder = infos[i] == null ? -1 : this.holder(infos[i], ids);
            if (holder >= 0 && holder != i && waits[holder] && isInLane(all[holder])) {
                found = all[i].getName() + " wants " + infos[i].getLockName() + ", but " + all[holder].getName() + " holds it and waits";
                if (found.equals(this.before)) { // still, after a second
                    LOGGER.error("[Weft] The threads of the tick wait for each other: {}{}", found, stacks());
                    OneThread.because("threads that waited for each other", null);
                    goes = all[holder];
                }
            }
        }
        this.before = found;
        return everybody;
    }

    private static Thread[] all() {
        final AreaThread[] helpers = Crew.threads();
        final Thread[] all = new Thread[helpers.length + 1];
        all[0] = MinecraftServer.getServer().serverThread;
        System.arraycopy(helpers, 0, all, 1, helpers.length);
        return all;
    }

    /** Whoever waits awake is at work as Java sees it, so where it is counts as well. */
    private static boolean waits(final Thread thread, final boolean isServer) {
        final Thread.State state = thread.getState();
        final StackTraceElement[] frames = thread.getStackTrace();
        if (isInLane(frames)) {
            return true; // also if a plugin has called for it
        }
        if (isServer && waitsForChunk(frames) && isChunkSystemAtWork()) {
            return false; // a slow disk, or land that nobody has seen yet: on one thread it would take as long
        }
        if (isServer) { // code of a plugin may read a page or ask a database, and everybody waits, as in Paper
            for (final StackTraceElement frame : frames) {
                if (isOfPlugin(frame.getClassName())) {
                    return state == State.BLOCKED;
                }
            }
        }
        return state != State.RUNNABLE;
    }

    private static boolean waitsForChunk(final StackTraceElement[] frames) {
        for (final StackTraceElement frame : frames) {
            final String name = frame.getClassName();
            if (name.startsWith("net.minecraft.server.level.ServerChunkCache") || name.startsWith("ca.spottedleaf.moonrise.patches.chunk_system.")) {
                return true;
            } else if (isLane(name)) {
                return false; // what is behind that is not what it waits for
            }
        }
        return false;
    }

    /**
     * Whether a thread that loads, makes or saves chunks does something. If none does while the server thread waits for a chunk, that chunk will never come, and then a thread of the tick can be
     * the reason: it may hold a lock that one of them wants.
     */
    private static boolean isChunkSystemAtWork() {
        for (final Map.Entry<Thread, StackTraceElement[]> entry : Thread.getAllStackTraces().entrySet()) {
            final String name = entry.getKey().getName();
            if ((name.contains(" Common Worker #") || name.contains(" I/O Worker #")) && isAtWork(entry.getKey().getState(), entry.getValue())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isAtWork(final State state, final StackTraceElement[] frames) {
        if (state == State.RUNNABLE) {
            return true;
        } else if (state != State.BLOCKED) { // a generator of a plugin may wait for something, as the server thread may
            for (final StackTraceElement frame : frames) {
                if (isOfPlugin(frame.getClassName())) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isInLane(final Thread thread) {
        return isInLane(thread.getStackTrace());
    }

    /** Whether it waits in the lane, for an area, for a team or for something to do. */
    private static boolean isInLane(final StackTraceElement[] frames) {
        for (final StackTraceElement frame : frames) {
            final String name = frame.getClassName();
            if (!name.startsWith("java.") && !name.startsWith("jdk.") && !name.startsWith("weft.engine.Nap")) {
                return isLane(name);
            }
        }
        return false;
    }

    private static boolean isLane(final String name) {
        return name.startsWith("weft.lane.Lane") || name.startsWith("weft.area.") || name.startsWith("weft.team.Team");
    }

    private static boolean isOfPlugin(final String name) {
        for (final String known : SERVER) {
            if (name.startsWith(known)) {
                return false;
            }
        }
        return true;
    }

    /** Which of these threads has the lock that this one wants, perhaps through threads of plugins. -1: none. */
    private int holder(final ThreadInfo wants, final long[] ids) {
        ThreadInfo info = wants;
        for (int i = 0; i < 8 && info != null && info.getLockOwnerId() != -1L; ++i) {
            final long owner = info.getLockOwnerId();
            for (int j = 0; j < ids.length; ++j) {
                if (ids[j] == owner) {
                    return j;
                }
            }
            info = this.threads.getThreadInfo(owner, 0);
        }
        return -1;
    }

    private static String stacks() {
        final StringBuilder text = new StringBuilder();
        for (final Thread thread : all()) {
            text.append("\n  ").append(thread.getName()).append(", ").append(thread.getState());
            final StackTraceElement[] frames = thread.getStackTrace();
            for (int i = 0; i < Math.min(30, frames.length); ++i) {
                text.append("\n    at ").append(frames[i]);
            }
        }
        return text.toString();
    }
}
