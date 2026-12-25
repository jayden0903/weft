package weft.team;

import com.mojang.logging.LogUtils;
import java.io.BufferedOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.annotation.Nullable;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import weft.Counts;

/**
 * Writes down whole passes of a {@link Team}, to look at them afterwards: {@code -Dweft.team.record=file,players,skip,ticks,every[,touches]}. It begins {@code skip} ticks after so many players are there and
 * takes every {@code every}-th tick.
 *
 * <p>Without {@code touches}: begin and end of every turn, who ran it and the orders of the plan, with {@code -Dweft.counts} also instructions and cycles on both kinds of cores. In memory until the end.</p>
 *
 * <p>With {@code touches}: what each turn has asked the gates for (whom it writes, looks at and searches), and where its entity was before and after it. A text file. For one thread, because it costs a lot.</p>
 */
public final class Record {

    private static final String[] ARGS = System.getProperty("weft.team.record", "").split(",");
    public static final boolean ON = ARGS.length >= 5;
    static final boolean TOUCHES = ON && ARGS.length > 5 && ARGS[5].equals("touches");
    private static final int PLAYERS = ON ? Integer.parseInt(ARGS[1]) : 0;
    private static final int SKIP = ON ? Integer.parseInt(ARGS[2]) : 0;
    private static final int TICKS = ON ? Integer.parseInt(ARGS[3]) : 0;
    private static final boolean SCHEDULE = ON && Files.isReadable(Path.of("/proc/self/schedstat"));
    private static final com.sun.management.ThreadMXBean THREADS = ON ? (com.sun.management.ThreadMXBean)java.lang.management.ManagementFactory.getThreadMXBean() : null;
    private static final int EVERY = ON ? Integer.parseInt(ARGS[4]) : 1;

    /** This pass is written down. Written by the main thread before the others are told of the pass. */
    static boolean now;
    private static int first = -1;
    private static boolean done;
    /** The passes: for each a header, its orders, and what every member has written. */
    private static final List<long[]> PASSES = new ArrayList<>();
    private static final StringBuilder TEXT = new StringBuilder();
    private static final Map<Object, Set<Class<?>>> COVERED = new HashMap<>();

    // why a plan notes a use, written before it does. Only looked at with touches, that is on one thread
    static final int OWN = 0;
    static final int MEET = 1;
    static final int TARGET = 2;
    static final int WITNESS = 3;
    static final int LEASH = 4;
    static final int BRAIN = 5;
    static final int OWNER = 6;
    static final int WANT = 10;
    private static int why;
    private static final StringBuilder USES = new StringBuilder();

    // events of a member, five numbers each: what, begin, end, two for the cores
    static final int TURN = 0;
    static final int IDLE = 1;
    static final int REST = 2;
    static final int CALL = 3;
    static final int CLOCK = 4;
    /** Of the turn written before it: so long it has waited for listeners in the main thread, all together. */
    static final int LANE = 5;
    private static final int EVENT = 5;

    /** What one member writes. */
    static final class Of extends Apart {

        private long[] data = new long[1 << 14];
        private int at;
        private final long[] last = new long[Counts.READ];
        private final long[] next = new long[Counts.READ];
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder touches = new StringBuilder();
        /** When the turn last asked for anything outside of its own entity: what comes after that nobody has to wait for. */
        private long touched;
        private final StringBuilder before = new StringBuilder();
        private final Set<String> seen = new HashSet<>();
        private long pad0, pad1, pad2, pad3, pad4, pad5, pad6, pad7, pad8, pad9, pada, padb, padc, padd, pade, padf;

        /** From here on it counts. */
        void mark() {
            if (Counts.ON) {
                Counts.look(this.last);
            }
        }

        long waited;
        private long chain = 1L;

        /** How fast the core runs: a chain of 1024 steps, each waiting for the one before it, that no compiler can put together. About 5120 cycles, exactly what is counted beside it. */
        void clock() {
            if (Counts.ON) {
                Counts.look(this.last);
            }
            final long start = System.nanoTime();
            long number = this.chain;
            for (int i = 0; i < 1024; ++i) {
                number = (number ^ number >>> 29) * 6364136223846793005L;
            }
            this.chain = number | 1L;
            this.event(CLOCK, 0, 0, start, System.nanoTime());
            if (!Counts.ON) {
                this.data[this.at - 2] = this.stood();
                this.data[this.at - 1] = THREADS.getCurrentThreadAllocatedBytes();
            }
        }

        private RandomAccessFile schedule;
        private final byte[] line = new byte[96];

        /** Linux: so many nanoseconds this thread wanted to run and another one had its core, since it began. Elsewhere 0. */
        private long stood() {
            if (!SCHEDULE) {
                return 0L;
            }
            try {
                if (this.schedule == null) {
                    this.schedule = new RandomAccessFile("/proc/thread-self/schedstat", "r");
                }
                this.schedule.seek(0L);
                final int length = this.schedule.read(this.line);
                int i = 0;
                while (i < length && this.line[i] != ' ') {
                    ++i;
                }
                long nanos = 0L;
                while (++i < length && this.line[i] >= '0') {
                    nanos = nanos * 10L + this.line[i] - '0';
                }
                return nanos;
            } catch (final IOException e) {
                return 0L;
            }
        }

        void event(final int what, final int place, final int type, final long start, final long end) {
            if (this.at + EVENT > this.data.length) {
                this.data = Arrays.copyOf(this.data, this.data.length * 2);
            }
            final long[] data = this.data;
            final int at = this.at;
            data[at] = (long)what << 40 | (long)type << 24 | place;
            data[at + 1] = start;
            data[at + 2] = end;
            if (Counts.ON) {
                if (what == TURN || what == CLOCK) {
                    Counts.look(this.next);
                    final int half = Counts.READ / 2;
                    data[at + 3] = this.next[0] - this.last[0] << 32 | this.next[1] - this.last[1];
                    data[at + 4] = this.next[half] - this.last[half] << 32 | this.next[half + 1] - this.last[half + 1];
                    System.arraycopy(this.next, 0, this.last, 0, this.last.length);
                } else {
                    data[at + 3] = data[at + 4] = 0L;
                    Counts.look(this.last);
                }
            }
            this.at = at + EVENT;
        }

        // ---- touches

        void touch(final char what, final Object of) {
            final String text = what + String.valueOf(of);
            if (this.seen.add(text)) {
                this.touches.append(' ').append(text);
            }
            this.touched = System.nanoTime();
        }

        void searches(final Object type, final AABB box) {
            this.touches.append(" s").append(Interests.key(type).replace(' ', '_'));
            box(this.touches, box);
            synchronized (COVERED) {
                COVERED.computeIfAbsent(type, any -> new HashSet<>());
            }
            this.touched = System.nanoTime();
        }

        void asked(final AABB box) {
            this.touches.append(" q");
            box(this.touches, box);
            this.touched = System.nanoTime();
        }

        void begin(final Entity entity) {
            this.touched = 0L;
            this.touches.setLength(0);
            this.before.setLength(0);
            this.seen.clear();
            looks(this.before, entity);
        }

        void end(final int place, final Entity entity, final Plan plan, final int state, final long nanos) {
            if (this.touched != 0L) {
                this.touches.append(" z").append(System.nanoTime() - this.touched);
            }
            this.text.append("T ").append(place).append(' ').append(entity.getId()).append(' ').append(plan.kinds[place].name()).append(' ').append(state).append(' ').append(plan.resource[place]).append(' ').append(nanos)
                .append(" |").append(this.before).append(" |");
            looks(this.text, entity);
            this.text.append(" |").append(this.touches).append('\n');
        }
    }

    private Record() {
    }

    private static void box(final StringBuilder out, final AABB box) {
        for (final double number : new double[] {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ}) {
            out.append(',').append(Math.round(number * 10000.0) / 10000.0);
        }
    }

    /** What others can see of an entity: its box, its way, where it looks, and everything else as one number. */
    private static void looks(final StringBuilder out, final Entity entity) {
        out.append(' ');
        final int at = out.length();
        box(out, entity.getBoundingBox());
        out.setCharAt(at, ' ');
        final Vec3 way = entity.getDeltaMovement();
        out.append(' ').append(way.x).append(',').append(way.y).append(',').append(way.z);
        out.append(' ').append(entity.getYRot()).append(',').append(entity.getXRot()).append(',').append(entity.getYHeadRot());
        int hash = entity.getPose().ordinal();
        hash = hash * 31 + (entity.isRemoved() ? 1 : 0) + (entity.isOnFire() ? 2 : 0) + (entity.isInvisible() ? 4 : 0) + (entity.isShiftKeyDown() ? 8 : 0) + (entity.isSprinting() ? 16 : 0) + (entity.isInWater() ? 32 : 0)
            + (entity.onGround() ? 64 : 0);
        hash = hash * 31 + (entity.getVehicle() == null ? 0 : entity.getVehicle().getId());
        if (entity instanceof final LivingEntity living) {
            hash = hash * 31 + Float.floatToIntBits(living.getHealth());
            hash = hash * 31 + (living.getLastHurtByMob() == null ? 0 : living.getLastHurtByMob().getId());
        }
        if (entity instanceof final Mob mob) {
            hash = hash * 31 + (mob.getTarget() == null ? 0 : mob.getTarget().getId());
        }
        if (entity instanceof final ItemEntity item) {
            hash = hash * 31 + item.getItem().getCount();
        }
        out.append(' ').append(hash);
    }

    // ---- the main thread

    static void because(final int reason) {
        if (TOUCHES) {
            why = reason;
        }
    }

    static void use(final int turn, final int resource, final int mode) {
        USES.append(' ').append(turn).append(',').append(resource).append(',').append(mode).append(',').append(why);
    }

    static void beginPass() {
        if (done) {
            return;
        }
        final int tick = MinecraftServer.currentTick;
        if (first < 0) {
            if (MinecraftServer.getServer().getPlayerCount() < PLAYERS) {
                return;
            }
            first = tick + SKIP;
        }
        if (tick >= first + TICKS) {
            done = true;
            final Thread writer = new Thread(Record::save, "Weft record");
            writer.setDaemon(true);
            writer.start();
            return;
        }
        now = tick >= first && (tick - first) % EVERY == 0;
    }

    /** Before a plan is made. */
    static void newPlan() {
        USES.setLength(0);
    }

    /** The same for the loop of one thread without a team. */
    private static final Of SERIAL = ON ? new Of() : null;
    private static long serialStart;
    private static int serialTurns;

    /**
     * Before {@code list.forEach}. Only what the server thread runs is written down: other areas have their turns at the same time on other threads.
     *
     * @return whether this loop is written down
     */
    public static boolean beginSerial() {
        if (!weft.area.Here.onServerThread()) {
            return false;
        }
        beginPass();
        if (now) {
            serialStart = System.nanoTime();
            serialTurns = 0;
            SERIAL.clock();
            SERIAL.mark();
        }
        return now;
    }

    public static long serialTurn() {
        return now ? System.nanoTime() : 0L;
    }

    public static void endSerialTurn(final Entity entity, final long start) {
        if (now) {
            SERIAL.event(TURN, serialTurns++, typeOf(entity), start, System.nanoTime());
        }
    }

    public static void endSerial() {
        if (now) {
            now = false;
            SERIAL.clock();
            final long[] pass = new long[9 + SERIAL.at];
            pass[0] = MinecraftServer.currentTick;
            pass[1] = 2L;
            pass[2] = serialTurns;
            pass[3] = 1L;
            pass[4] = serialStart;
            pass[5] = System.nanoTime();
            pass[8] = SERIAL.at;
            System.arraycopy(SERIAL.data, 0, pass, 9, SERIAL.at);
            SERIAL.at = 0;
            if (serialTurns >= PLAYERS) { // not the few of an area beside the crowd
                PASSES.add(pass);
            }
        }
    }

    static void endPass(final Plan plan, final Member[] members, final int count, final boolean ofPlayers, final long start, final long end) {
        now = false;
        final Plan.Orders orders = plan.orders();
        if (TOUCHES) {
            TEXT.append("P ").append(MinecraftServer.currentTick).append(' ').append(ofPlayers ? 1 : 0).append(' ').append(plan.size).append(' ').append(count).append(' ').append(end - start).append('\n').append('E');
            for (int i = 0; i < orders.count(); ++i) {
                TEXT.append(' ').append(orders.pairs()[i] >>> 32).append('>').append((int)orders.pairs()[i]);
            }
            TEXT.append("\nY").append(USES).append('\n').append("I");
            for (int i = 0; i < Interests.count(); ++i) {
                TEXT.append(' ').append(Interests.key(Interests.type(i)).replace(' ', '_'));
            }
            TEXT.append('\n');
            for (int i = 0; i < plan.size; ++i) {
                final Entity entity = plan.entities[i];
                if (entity != null) {
                    TEXT.append("U ").append(i).append(' ').append(entity.getId()).append(' ').append((int)plan.loud.how[i]);
                    if (!ofPlayers) {
                        TEXT.append(' ');
                        plan.describeUses(i, TEXT);
                    }
                    TEXT.append('\n');
                    COVERED.forEach((type, classes) -> {
                        if (classes.add(entity.getClass())) {
                            TEXT.append("C ").append(Interests.key(type).replace(' ', '_')).append(' ').append(Kind.of(entity).name()).append(' ').append(Interests.covers(type, entity) ? 1 : 0).append('\n');
                        }
                    });
                }
            }
            for (int i = 0; i < count; ++i) {
                TEXT.append(members[i].record.text);
                members[i].record.text.setLength(0);
            }
            return;
        }
        int size = 8 + orders.count();
        for (int i = 0; i < count; ++i) {
            size += 1 + members[i].record.at;
        }
        final long[] pass = new long[size];
        pass[0] = MinecraftServer.currentTick;
        pass[1] = ofPlayers ? 1L : 0L;
        pass[2] = plan.size;
        pass[3] = count;
        pass[4] = start;
        pass[5] = end;
        pass[6] = orders.count();
        pass[7] = plan.fenceCount;
        System.arraycopy(orders.pairs(), 0, pass, 8, orders.count());
        int at = 8 + orders.count();
        for (int i = 0; i < count; ++i) {
            final Of of = members[i].record;
            pass[at++] = of.at;
            System.arraycopy(of.data, 0, pass, at, of.at);
            at += of.at;
            of.at = 0;
        }
        PASSES.add(pass);
    }

    private static void save() {
        try {
            if (TOUCHES) {
                Files.write(Path.of(ARGS[0]), TEXT.toString().getBytes(StandardCharsets.UTF_8));
                TEXT.setLength(0);
            } else {
                try (DataOutputStream out = new DataOutputStream(new BufferedOutputStream(Files.newOutputStream(Path.of(ARGS[0])), 1 << 20))) {
                    final var types = BuiltInRegistries.ENTITY_TYPE;
                    out.writeUTF(IntStream.range(0, types.size()).mapToObj(id -> types.getKey(types.byId(id)).getPath()).collect(Collectors.joining(",")));
                    out.writeInt(PASSES.size());
                    for (final long[] pass : PASSES) {
                        out.writeInt(pass.length);
                        for (final long number : pass) {
                            out.writeLong(number);
                        }
                    }
                }
                PASSES.clear();
            }
            LogUtils.getLogger().info("[weft-record] written: {}", ARGS[0]);
        } catch (final IOException e) {
            LogUtils.getLogger().error("[weft-record] Nothing was written", e);
        }
    }

    static int typeOf(@Nullable final Entity entity) {
        return entity == null ? 0xFFFF : BuiltInRegistries.ENTITY_TYPE.getId(entity.getType());
    }
}
