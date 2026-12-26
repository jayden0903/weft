package weft.area;

import com.mojang.logging.LogUtils;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.StringJoiner;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.BlockEntityType;
import org.slf4j.Logger;
import weft.Switch;
import weft.team.Team;

/**
 * The way back to one thread: by hand before the start, and by itself while the server runs.
 *
 * <p><b>By hand.</b> {@code -Dweft.parallel=false}, or {@code one-thread=true} in {@code config/weft.properties} where nobody can set options of Java. Then areas and teams are off, whatever their own
 * options say. The server writes the file when it starts with several threads, so that it is there when somebody looks for it.</p>
 *
 * <p><b>By itself.</b> Nobody knows all plugins. If something goes wrong in a tick that several threads run, that tick goes on to its end, a line in the log says what it was, and from the next one on the server
 * thread does everything alone, in Paper's order, until the restart. What counts as going wrong:</p>
 * <ul>
 * <li>{@link Areas#report}: an area has lost somebody, or a thread has touched what is not its own, see {@link Witness}</li>
 * <li>an exception that leaves the tick of an area. With one thread it stops the server, as in Paper: whatever is broken for good comes again in the next tick and does that then</li>
 * <li>an exception in the turn of an entity or a block entity. Paper removes them for that, and plugins cause it there too: a weapon that they take from a skeleton while it aims. So it stays, and the next
 * ticks run on one thread to see whether the same exception comes there. If it does it is Paper's from then on. If not, several threads go on, but only {@value #STRIKES} times in half an hour. Then
 * the server stays with one, unless the exception comes there after all</li>
 * <li>threads that wait for each other, see {@link Standstill}</li>
 * </ul>
 */
public final class OneThread {

    private static final Logger LOGGER = LogUtils.getLogger();
    private static final Path FILE = Path.of("config", "weft.properties");
    private static final String NAME = "one-thread";
    private static final Pattern LINE = Pattern.compile("(?m)^[ \\t]*" + NAME + "[ \\t]*[=:]([^#\\r\\n]*)");

    /** What whoever has written the file has to know, or null. */
    @Nullable
    private static String problem;

    /** Null, or off if somebody has said before the start that there is to be one thread. For the switches that need several. */
    @Nullable
    public static final Switch TOLD = Boolean.parseBoolean(System.getProperty("weft.parallel", Boolean.toString(!isInFile()))) ? null : new Switch("parallel", false, false);

    /** Off: whatever happens, several threads go on. For tests that look for more than one fault. */
    static final Switch SWITCH = Switch.of("areas.fallback", !Boolean.getBoolean("weft.areas.verify"));
    /** So many ticks run on one thread after an exception in a turn. */
    private static final int LOOKS = 100;
    static final int STRIKES = 3;
    private static final int FORGETS = 36_000;

    /** What has gone wrong, and there is only one thing that it can be. Written once, by whoever sees it first. */
    @Nullable
    private static volatile String reason;

    /** An exception that has only been seen while several threads ran the tick. */
    private record Strike(String exception, String who, int tick) {
    }

    /** The last ones. Guarded by itself. */
    private static final List<Strike> SEEN = new ArrayList<>();
    /** Those that come on one thread too. */
    private static final Set<String> USUAL = ConcurrentHashMap.newKeySet();
    /** One has come in this tick. */
    private static volatile boolean struck;

    // main thread
    private static boolean alone;
    /** The last tick for which there were helpers. */
    private static volatile int severalAt = Integer.MIN_VALUE;
    /** 0: as long as there are so many strikes. */
    private static int looksUntil;

    private OneThread() {
    }

    // ---- by hand

    private static boolean isInFile() {
        if (!Files.exists(FILE)) {
            return false;
        }
        final String value;
        try {
            value = valueIn(Files.readAllBytes(FILE));
        } catch (final IOException e) {
            problem = FILE + " can not be read, so it does not count: " + e;
            return false;
        }
        if (value == null) {
            problem = FILE + " has no line " + NAME + "=true or " + NAME + "=false, so it does not count";
            return false;
        }
        return switch (value) {
            case "true", "yes", "on", "1" -> true;
            case "false", "no", "off", "0", "" -> false;
            default -> {
                problem = NAME + "=" + value + " in " + FILE + " is neither true nor false, so one thread it is";
                yield true;
            }
        };
    }

    /**
     * People write this file, on all kinds of systems: Notepad puts a mark in front, PowerShell writes two bytes for a character, and somebody adds why behind the value. The line is plain letters in all of
     * them, so only these are looked at.
     *
     * @return null if there is no such line
     */
    @Nullable
    static String valueIn(final byte[] file) {
        final Matcher line = LINE.matcher(new String(file, StandardCharsets.ISO_8859_1).replaceAll("[^\\t\\r\\n -~]", ""));
        String value = null;
        while (line.find()) {
            value = line.group(1).trim().toLowerCase(Locale.ROOT);
        }
        return value;
    }

    /** The server starts. One line says how many threads there can be, whatever has been set. */
    public static void started() {
        if (problem != null && System.getProperty("weft.parallel") == null) {
            LOGGER.warn("[Weft] {}", problem);
        }
        if (TOLD != null || !Areas.ENABLED || Crew.parallelism() == 1) {
            LOGGER.info("[Weft] The tick runs on one thread{}", why());
            return;
        }
        if (!Files.exists(FILE)) {
            write(false, "");
        }
        LOGGER.info("[Weft] {} threads run the tick. Back to one: {}=true in {}", Crew.parallelism(), NAME, FILE);
        Standstill.watch();
    }

    /** Why there is nobody but the server thread since the start. */
    private static String why() {
        if (TOLD != null) {
            return ", as " + (System.getProperty("weft.parallel") != null ? "-Dweft.parallel" : FILE) + " says";
        }
        return Defaults.PARALLEL || System.getProperty("weft.areas") != null ? ", as the start command says" : ": several need " + Defaults.LEAST + " processors, this server may use " + Defaults.CORES;
    }

    private static void write(final boolean one, final String why) {
        try {
            Files.createDirectories(FILE.toAbsolutePath().getParent());
            Files.writeString(FILE, "# Weft runs the tick on several threads. Plugins do not notice, their code stays on the server thread.\n"
                + "# If you think that something is wrong because of that: true, and start the server again. Then one thread runs it, as on Paper.\n" + why + NAME + "=" + one + "\n");
        } catch (final IOException e) {
            LOGGER.warn("[Weft] {} can not be written: {}", FILE, e.toString());
        }
    }

    /** The threads stand and nothing helps: whoever starts the server again gets one that works. Any thread. */
    static void next() {
        write(true, "# Written by the server at " + java.time.LocalDateTime.now().withNano(0) + ": its threads waited for each other and it could not go on.\n");
    }

    // ---- by itself

    /** Whether the server thread runs this tick alone although it has helpers. */
    public static boolean isOn() {
        return alone;
    }

    /** The server thread begins a tick, nobody else has anything to do. */
    public static void begin() {
        if (Crew.areAway() && !Areas.divides()) {
            Crew.sendAway(false); // nobody else calls them back
        }
        if (!alone) {
            if (Crew.parallelism() > 1) {
                severalAt = MinecraftServer.currentTick;
            }
            if ((reason != null || struck) && !Crew.isBusy()) {
                alone = true;
                struck = false;
                looksUntil = strikes() < STRIKES ? MinecraftServer.currentTick + LOOKS : 0;
                Crew.use(0);
            }
        } else if (reason == null && (looksUntil != 0 ? MinecraftServer.currentTick >= looksUntil : strikes() < STRIKES)) {
            alone = false;
            Crew.use(Crew.THREADS);
        }
    }

    private static int strikes() {
        synchronized (SEEN) {
            return SEEN.size();
        }
    }

    /**
     * Something is wrong that can only be because several threads run the tick. Any thread, in the middle of anything: nothing changes until the next tick.
     *
     * @param thrown for the log
     */
    public static void because(final String what, @Nullable final Throwable thrown) {
        if (!SWITCH.on()) {
            return;
        }
        synchronized (OneThread.class) {
            if (reason != null) {
                return;
            }
            reason = what;
        }
        if (thrown != null) {
            LOGGER.error("[Weft] {}", what, thrown);
        }
        LOGGER.error("[Weft] Something went wrong while several threads ran the tick: {}. The server goes on with one thread until it is restarted. Please report this, with the log.", what);
    }

    /** Whether several threads run the tick, and something that goes wrong in it can be their fault. */
    private static boolean areSeveral() {
        return SWITCH.on() && !alone && (Areas.isAsking() || Team.isRunning());
    }

    /**
     * An exception has left the tick of an area, of a crowd or of a level.
     *
     * @return false if it has to stop the server, as it does with one thread
     */
    static boolean takes(final Throwable thrown) {
        if (!SWITCH.on() || alone || Crew.parallelism() == 1 && MinecraftServer.currentTick - LOOKS > severalAt || isDeadly(thrown)) { // what is broken can show a little later
            return false;
        }
        because("an exception in the tick of an area, " + nameOf(thrown), thrown); // the next one stops the server, with this one in the log
        return true;
    }

    /**
     * An entity or a block entity has thrown an exception in its turn, and Paper would remove it.
     *
     * @return whether it stays
     */
    public static boolean spares(final Object who, final Throwable thrown) {
        if (!SWITCH.on() || !Areas.ENABLED || isDeadly(thrown)) {
            return false;
        }
        final String exception = nameOf(thrown);
        if (!areSeveral()) {
            if (USUAL.add(exception)) {
                synchronized (SEEN) {
                    if (SEEN.removeIf(strike -> strike.exception.equals(exception))) {
                        LOGGER.warn("[Weft] {} comes on one thread too, so it is not because of the threads", exception);
                    }
                }
            }
            return false;
        }
        if (USUAL.contains(exception)) {
            return false;
        }
        final int now = MinecraftServer.currentTick;
        final String name = who instanceof final Entity entity ? entity.getType().toShortString() : who instanceof final BlockEntity block ? String.valueOf(BlockEntityType.getKey(block.getType())) : who.getClass().getSimpleName();
        synchronized (SEEN) {
            if (struck) {
                return true; // the same tick
            }
            struck = true;
            SEEN.removeIf(strike -> now - strike.tick > FORGETS);
            SEEN.add(new Strike(exception, name, now));
            if (SEEN.size() < STRIKES) {
                LOGGER.warn("[Weft] The {} stays. The next {} ticks run on one thread, to see whether that exception comes there too", name, LOOKS);
            } else {
                LOGGER.error("[Weft] {} exceptions that did not come on one thread: {}. The server goes on with one thread until it is restarted, or until they come there too. Please report this, with the log.", SEEN.size(), list());
            }
        }
        return true;
    }

    private static String list() {
        final StringJoiner list = new StringJoiner("; ");
        for (final Strike strike : SEEN) {
            list.add(strike.exception + " in the turn of a " + strike.who);
        }
        return list.toString();
    }

    private static boolean isDeadly(final Throwable thrown) {
        for (Throwable cause = thrown; cause != null; cause = cause.getCause() == cause ? null : cause.getCause()) {
            if (cause instanceof VirtualMachineError && !(cause instanceof StackOverflowError)) {
                return true;
            }
        }
        return false;
    }

    private static String nameOf(final Throwable thrown) {
        Throwable first = thrown;
        while (first.getCause() != null && first.getCause() != first) {
            first = first.getCause();
        }
        final StackTraceElement[] stack = first.getStackTrace();
        return first.getClass().getSimpleName() + (stack.length == 0 ? "" : " at " + stack[0].getClassName().substring(stack[0].getClassName().lastIndexOf('.') + 1) + "." + stack[0].getMethodName() + ":" + stack[0].getLineNumber());
    }

    // ---- to look at

    static String describe() {
        if (TOLD != null || !Areas.ENABLED || Crew.isEmpty()) {
            return "The tick runs on one thread" + why();
        }
        if (reason != null) {
            return "One thread until the restart, because something went wrong: " + reason;
        }
        synchronized (SEEN) {
            return SEEN.isEmpty() ? "" : (alone ? "One thread at the moment" : "Several threads again") + ", because of exceptions that have not come on one thread yet: " + list();
        }
    }

    // for tests

    static void forget() {
        reason = null;
        struck = false;
        alone = false;
        looksUntil = 0;
        severalAt = Integer.MIN_VALUE;
        SEEN.clear();
        USUAL.clear();
    }
}
