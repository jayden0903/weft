package weft;

import com.mojang.logging.LogUtils;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadMXBean;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import net.minecraft.server.MinecraftServer;
import weft.area.AreaThread;
import weft.area.Crew;

/**
 * Begin and end of every piece of work of every thread of the {@link Crew}, for looking at whole ticks afterwards: {@code -Dweft.picture=file,players,skip,ticks}. It begins {@code skip} ticks after so many
 * players are there and writes the file after {@code ticks} ticks. {@code scripts/picture.py} reads it.
 *
 * <p>Costs two looks at the clock per piece, and per tick one question to the system for each thread. Without the property nothing.</p>
 */
public final class Picture {

    public enum Piece {
        /** Main thread. The number is that of the tick, then how many threads there are. */
        TICK, PHASE,
        /** Processor time in this tick: not an interval, the third number is in nanoseconds. */
        CPU,
        /** Main thread: a {@link weft.area.Work} was there from its publication to its end; its publication with waking; waking alone. */
        WORK, PUBLISH, WAKE,
        /** A thread sleeps, looks for work, or is inside of one. */
        PARK, AWAIT, IN, ASIDE,
        /** A strip of the tracker, the chunks for a player, an item of a loop that runs ahead or of a plain one, a whole area. */
        TRACK, SENDS, AHEAD, JOB, AREA,
        /** Of a team: up to the publication, the steps of the plan, a turn, everything after the last one. */
        PREPARE, ENTER, USE, LINK, TURN, FINISH,
        /** Waiting: for a step of the plan, for a turn that may begin or the last one, for the write right, for an entity, for the main thread at a call, for those who stand, for the end of a pass, for a chunk that another
         * thread writes. */
        PLAN_WAIT, IDLE, RIGHT, HOLDER, REST, STOP, LAST, CHUNK
    }

    private static final String[] ARGS = System.getProperty("weft.picture", "").split(",");
    public static final boolean ON = ARGS.length == 4 && Weft.TIMINGS;
    private static final int PLAYERS = ON ? Integer.parseInt(ARGS[1]) : 0;
    private static final int SKIP = ON ? Integer.parseInt(ARGS[2]) : 0;
    private static final int TICKS = ON ? Integer.parseInt(ARGS[3]) : 0;
    private static final int SLOTS = ON ? Crew.THREADS + 1 : 0;
    private static final ThreadMXBean BEANS = ManagementFactory.getThreadMXBean();

    /** What a thread writes into, its own cache lines. */
    private static final class Pen {

        private long[] data;
        private int at;
        private long cpu;
        private long a, b, c, d, e, f, g, h;
    }

    private static final Pen[] PENS = new Pen[SLOTS];

    private static volatile boolean drawing;
    private static boolean done;
    private static int seen;
    private static int ticks;
    private static int full;

    private Picture() {
    }

    /** The clock, or 0 if nobody wants to know. */
    public static long start() {
        return ON && drawing ? System.nanoTime() : 0L;
    }

    public static void end(final Piece piece, final int number, final long start) {
        if (ON && start != 0L && drawing) {
            write(Crew.slot(), piece, number, start, System.nanoTime());
        }
    }

    /** The end of one is the start of the next. */
    public static long next(final Piece piece, final int number, final long start) {
        if (ON && start != 0L && drawing) {
            final long now = System.nanoTime();
            write(Crew.slot(), piece, number, start, now);
            return now;
        }
        return 0L;
    }

    static void phase(final Timings.Phase phase, final long start, final long end) {
        if (ON && start != 0L && drawing && Crew.isOwner()) {
            write(0, Piece.PHASE, phase.ordinal(), start, end);
        }
    }

    private static void write(final int slot, final Piece piece, final int number, final long start, final long end) {
        if (slot >= SLOTS) {
            return;
        }
        final Pen pen = PENS[slot];
        if (pen == null) {
            return;
        }
        final int at = pen.at;
        if (at + 3 > pen.data.length) {
            full = slot + 1;
            return;
        }
        pen.data[at] = (long)number << 8 | piece.ordinal();
        pen.data[at + 1] = start;
        pen.data[at + 2] = end;
        pen.at = at + 3;
    }

    /** Main thread, before the clock of the tick starts. No work is there. */
    static void startTick() {
        if (!drawing) {
            if (done || MinecraftServer.getServer().getPlayerCount() < PLAYERS || ++seen <= SKIP) {
                if (seen == Math.max(1, SKIP - 60) && PENS[0] == null) { // not in a tick that counts
                    for (int i = 0; i < SLOTS; ++i) {
                        PENS[i] = new Pen();
                        PENS[i].data = new long[(i == 0 ? 3 : 2) << 22];
                    }
                }
                return;
            }
            drawing = true;
        }
        for (int i = 0; i < SLOTS; ++i) {
            PENS[i].cpu = cpu(i);
        }
    }

    static void endTick(final long start, final long end) {
        if (!drawing) {
            return;
        }
        final int tick = MinecraftServer.currentTick;
        write(0, Piece.TICK, tick << 8 | Crew.parallelism(), start, end);
        for (int i = 0; i < SLOTS; ++i) {
            write(0, Piece.CPU, i, start, start + cpu(i) - PENS[i].cpu);
        }
        if (++ticks == TICKS || full != 0) {
            drawing = false;
            done = true;
            final Thread writer = new Thread(Picture::save, "Weft picture");
            writer.setDaemon(true);
            writer.start();
        }
    }

    private static long cpu(final int slot) {
        if (slot == 0) {
            return BEANS.getCurrentThreadCpuTime();
        }
        final AreaThread thread = Crew.started(slot - 1);
        return thread == null ? 0L : BEANS.getThreadCpuTime(thread.threadId());
    }

    private static void save() {
        try {
            Thread.sleep(200L); // whoever is in the middle of a piece
            try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(ARGS[0])), 1 << 20))) {
                out.writeUTF(Stream.of(Piece.values()).map(Enum::name).collect(Collectors.joining(",")));
                out.writeUTF(Stream.of(Timings.PHASES).map(Enum::name).collect(Collectors.joining(",")));
                final var types = net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE;
                out.writeUTF(java.util.stream.IntStream.range(0, types.size()).mapToObj(id -> types.getKey(types.byId(id)).getPath()).collect(Collectors.joining(",")));
                out.writeInt(SLOTS);
                for (final Pen pen : PENS) {
                    out.writeInt(pen.at);
                    for (int i = 0; i < pen.at; ++i) {
                        out.writeLong(pen.data[i]);
                    }
                    pen.data = new long[0];
                    pen.at = 0;
                }
            }
            LogUtils.getLogger().info("[weft-picture] {} ticks in {}{}", ticks, ARGS[0], full == 0 ? "" : ", then the memory of thread " + (full - 1) + " was full");
        } catch (final IOException | InterruptedException e) {
            LogUtils.getLogger().error("[weft-picture] Nothing was written", e);
        }
    }

    /** For {@link Piece#TURN}: the place in the list and the type. */
    public static int turn(final int place, final net.minecraft.world.entity.Entity entity) {
        return place << 8 | net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.getId(entity.getType()) & 0xFF;
    }
}
