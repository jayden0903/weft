package weft.area;

import javax.annotation.Nullable;
import weft.Switch;
import weft.engine.ReadyTime;

/**
 * Whether the server thread itself stands ready for a good part of the time and gets no processor. That is so while many players join a server with few processors: the network threads, the compiler and the
 * threads of plugins want more than there is. A team is no help then. Whoever has begun a turn stands in the middle of it, the server thread waits for him at the end of each kind of work, and he has to be
 * woken again and again. {@link TeamGain} finds that out too, but it needs forty ticks for it, begins again when the load changes, and here those are the long ones. So there is no team, and no trial, until
 * there is room again. Whole areas still go to the other threads: of those nobody has to wait for one that has not begun.
 *
 * <p>Only where the system counts it, on Linux. Server thread only.</p>
 */
public final class FullMachine {

    private static final Switch SWITCH = Switch.of("team.room", true);
    /** Such a part of the time without a processor is much, and with this one it is over. */
    private static final double MUCH = 0.25;
    private static final double LITTLE = 0.15;
    /** How much of the ticks before still counts in each. */
    private static final double KEEPS = 7.0 / 8.0;

    @Nullable
    private static ReadyTime time;
    private static boolean asked;
    private static int lastTick;
    private static long lastNow;
    private static long lastStood;
    private static double wall;
    private static double stood;
    private static boolean full;

    private FullMachine() {
    }

    /** Once per tick. Some microseconds. */
    static void next() {
        if (!asked) {
            asked = true;
            time = ReadyTime.ofThisThread();
        }
        if (time == null || !SWITCH.on()) {
            full = false;
            return;
        }
        final long now = System.nanoTime();
        final long stoodNow = time.nanos();
        if (stoodNow < 0L) {
            time = null;
            return;
        }
        final int tick = net.minecraft.server.MinecraftServer.currentTick;
        if (lastNow == 0L || tick != lastTick + 1) { // one thread has run the last ticks, or the server was paused: a gap says nothing about this tick, and would outweigh the next thirty
            wall = stood = 0.0;
            full = false;
        } else {
            wall = wall * KEEPS + (now - lastNow);
            stood = stood * KEEPS + (stoodNow - lastStood);
            full = isFull(full, stood / wall);
        }
        lastTick = tick;
        lastNow = now;
        lastStood = stoodNow;
    }

    static boolean isFull(final boolean before, final double part) {
        return part > (before ? LITTLE : MUCH);
    }

    public static boolean isFull() {
        return full;
    }

    /** For the log: the part of the time in percent. */
    static int percent() {
        return wall == 0.0 ? 0 : (int)Math.round(100.0 * stood / wall);
    }
}
