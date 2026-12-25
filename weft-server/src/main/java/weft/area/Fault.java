package weft.area;

import net.minecraft.server.MinecraftServer;
import weft.lane.Lane;

/**
 * Something that goes wrong on purpose, once: {@code -Dweft.areas.fault=<what>}, for the test of {@link OneThread} in a running server. What that can be stands at the places that ask. Without the option they
 * cost nothing.
 */
public final class Fault {

    private static final String WHAT = System.getProperty("weft.areas.fault", "");
    public static final boolean ON = !WHAT.isEmpty();
    private static final int AFTER = Integer.getInteger("weft.areas.fault.after", 400);
    /** So often, 150 ticks after each other. */
    private static final int TIMES = Integer.getInteger("weft.areas.fault.times", 1);
    private static int done;
    private static volatile int next = AFTER;
    private static volatile boolean holds;
    private static volatile Area wanted;
    private static final Object LOCK = new Object();

    private Fault() {
    }

    /** Whether it happens here and now: once, while an area thread runs, or in a team. */
    public static boolean is(final String what) {
        return WHAT.equals(what) && MinecraftServer.currentTick > next && take();
    }

    private static synchronized boolean take() {
        if (MinecraftServer.currentTick <= next) {
            return false;
        }
        next = ++done < TIMES ? MinecraftServer.currentTick + 150 : Integer.MAX_VALUE;
        return true;
    }

    /** A turn throws an exception, on an area thread. With {@code always} the same entity does so in each of its turns, on any thread. */
    private static Object always;

    public static void inTurn(final Object who) {
        if (Here.onAreaThread() && is("turn") || who == always) {
            throw new java.util.ConcurrentModificationException("on purpose");
        }
        if (Here.onAreaThread() && !(who instanceof net.minecraft.world.entity.player.Player) && is("always")) {
            always = who;
            throw new java.util.ConcurrentModificationException("on purpose, always");
        }
        if (Here.onAreaThread() && is("lock")) { // as a list of a plugin in the server would do it: its lock held, and an event
            synchronized (LOCK) {
                Lane.call(Here.now(), () -> {
                    synchronized (LOCK) { // the server thread wants it as well
                        LOCK.notifyAll();
                    }
                });
            }
        }
        if (Here.onAreaThread() && is("server")) { // the other way round: the server thread holds it and wants this area
            final Area area = Here.now().area;
            holds = false;
            wanted = area;
            for (final long start = System.nanoTime(); !holds && System.nanoTime() - start < 1_000_000_000L; ) {
                Thread.onSpinWait();
            }
            synchronized (LOCK) {
                LOCK.notifyAll();
            }
        }
        if (wanted != null && !Here.onAreaThread()) {
            final Area area = wanted;
            wanted = null;
            synchronized (LOCK) {
                holds = true;
                Lane.reach(area);
            }
        }
        if (Here.onAreaThread() && is("report")) {
            Areas.report("on purpose");
        }
        if (Here.onAreaThread() && is("stand")) {
            for (final long start = System.nanoTime(); System.nanoTime() - start < 14_000_000_000L; ) { // somebody can wake it before that
                java.util.concurrent.locks.LockSupport.parkNanos(LOCK, 1_000_000_000L);
            }
        }
    }

    public static void inBlock() {
        if (Here.onAreaThread() && is("block")) {
            throw new java.util.ConcurrentModificationException("on purpose");
        }
    }

    /** Between the turns, where nobody catches it before the end of the area. */
    public static void inArea(final String step) {
        if (Crew.parallelism() > 1 && is(step)) {
            throw new IllegalStateException("on purpose, " + step);
        }
    }
}
