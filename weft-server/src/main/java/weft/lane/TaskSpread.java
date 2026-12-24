package weft.lane;

import java.io.InputStream;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;
import javax.annotation.Nullable;
import net.minecraft.server.MinecraftServer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.World;
import org.bukkit.craftbukkit.scheduler.CraftTask;
import org.bukkit.plugin.Plugin;
import org.bukkit.scheduler.BukkitTask;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import weft.Weft;
import weft.compat.ClassSum;

/**
 * {@code -Dweft.tasks.spread=Skript}: the repeating tasks of the plugins in this list start in different ticks. Scripts that
 * are loaded together, all with {@code every second}, otherwise run in the same tick for as long as the server is up.
 *
 * <p><b>What this changes:</b> two scripts with the same period no longer run directly one after the other. The second one may
 * see values that are up to one period older than on Paper. Nobody can see from outside whether two scripts depend on each
 * other, so this is never on by itself. {@code -Dweft.tasks.spread.except=<script>,<script>} keeps scripts where they are.
 * It is meant for tasks that run for as long as the server does. A plugin that counts down with a task of its own
 * ({@code runTaskTimer(plugin, task, 20, 20)}) begins up to a second later, and a task that is cancelled right after its first
 * run on Paper may not run at all: do not name such a plugin.</p>
 *
 * <p>Only the first run is moved, and only to a later tick, by less than the period and less than a second. From then on the
 * period is exact. The place, a tick of the second or of a shorter period, is given in turn, in the order in which the tasks
 * are registered. So scripts stand apart in the same way after every start with the same scripts, and those that are loaded in
 * another tick, or again, do not end up in the tick of others by chance. Moved are sync tasks with a period of at least
 * {@link #SHORTEST} ticks whose first delay is the period and whose code holds no world: {@code every ... in world} follows the
 * time of day and stays where it is.</p>
 */
public final class TaskSpread {

    private static final Logger LOGGER = LoggerFactory.getLogger("Weft");
    private static final int SHORTEST = 5;
    private static final int SECOND = 20;

    private static final boolean OFF = "false".equals(System.getProperty("weft.all")); // runs Paper's code
    private static final Set<String> PLUGINS = OFF ? Set.of() : names("weft.tasks.spread");
    private static final Set<String> EXCEPT = names("weft.tasks.spread.except");
    private static final boolean ON = !PLUGINS.isEmpty();

    static {
        Weft.register("tasks.spread", ON);
    }

    private record Moved(int id, String plugin, String name, long period, int by) {
    }

    // all guarded by the class
    private static final Map<Integer, Integer> TURN = new HashMap<>(); // how many have got a place, by the number of places there are
    private static final List<Moved> MOVED = new ArrayList<>();
    private static int cleanAt = 1000;
    private static int seen, movedAt; // until the line in the log
    private static boolean announced;
    @Nullable
    private static Boolean knownSkript;

    private TaskSpread() {
    }

    private static Set<String> names(final String property) {
        return Arrays.stream(System.getProperty(property, "").split(",")).map(name -> plain(name.trim()))
            .filter(name -> !name.isEmpty() && !name.equals("false")).collect(Collectors.toUnmodifiableSet());
    }

    /** Small letters, and one way to write accents and Hangul: the names of files come in another one from some systems. */
    private static String plain(final String name) {
        return Normalizer.normalize(name, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    /**
     * By how many ticks the first run of this task comes later. Any thread that registers a task.
     *
     * @param first the tick of the first run on Paper
     */
    public static long shift(final CraftTask task, final long first, final long delay, final long period) {
        return ON ? find(task, first, delay, period) : 0L;
    }

    private static synchronized long find(final CraftTask task, final long first, final long delay, final long period) {
        announce();
        final Plugin plugin = task.getOwner();
        if (plugin == null || !task.isSync() || !PLUGINS.contains(plugin.getName().toLowerCase(Locale.ROOT)) || period < SHORTEST) {
            return 0L;
        }
        movedAt = MinecraftServer.currentTick;
        seen += announced ? 0 : 1;
        final Runnable code = task.rTask;
        if (delay != period || code == null || holdsWorld(code, isSkript(code))) {
            return 0L;
        }
        String name = code.getClass().getName();
        final Script script = scriptOf(code);
        if (script != null) {
            name = script.name;
        }
        if (!EXCEPT.isEmpty() && (script == null ? isSkript(code) : script.isIn(EXCEPT))) {
            return 0L;
        }
        final int places = (int) Math.min(period, SECOND);
        final int turn = TURN.merge(places, 1, Integer::sum) - 1;
        final int by = (int) Math.floorMod(place(turn, places) - first, (long) places);
        if (MOVED.size() >= cleanAt) { // of scripts that were loaded again. Rarely: this looks through all tasks
            MOVED.removeIf(moved -> !Bukkit.getScheduler().isQueued(moved.id));
            cleanAt = Math.max(1000, 2 * MOVED.size());
        }
        MOVED.add(new Moved(task.getTaskId(), plugin.getName(), name, period, by));
        return by;
    }

    /** All places come once before one of them comes again, and those that follow each other are far apart. */
    static int place(final int turn, final int places) {
        int step = Math.max(1, (int) (places * 0.382));
        while (gcd(step, places) != 1) {
            --step;
        }
        return (int) ((long) turn * step % places);
    }

    private static int gcd(final int a, final int b) {
        return b == 0 ? a : gcd(b, a % b);
    }

    /** One line in the log, for the tasks of the first tick that had any: those of the start. */
    private static void announce() {
        if (seen != 0 && !announced && MinecraftServer.currentTick != movedAt) {
            announced = true;
            LOGGER.info("weft.tasks.spread: {} of {} repeating tasks of {} start up to {} ticks later than on Paper, so that they do not all run in the same tick. "
                + "Two scripts with the same period no longer run directly one after the other: the second may see values up to one period older. Countdowns of these plugins begin later too. The places: /weft plugins", MOVED.size(), seen, String.join(", ", PLUGINS), SECOND - 1);
        }
    }

    // ---- what a task is

    private static final Method NEXT_RUN = method("getNextRun"), PERIOD = method("getPeriod");

    private static Method method(final String name) {
        try {
            final Method method = CraftTask.class.getDeclaredMethod(name);
            method.setAccessible(true);
            return method;
        } catch (final ReflectiveOperationException e) {
            throw new ExceptionInInitializerError(e);
        }
    }

    /**
     * Whether the object or lambda has a world among its fields. Also true if that cannot be found out.
     *
     * @param within also look into the objects in its fields: another Skript may keep the worlds of {@code every ... in world}
     *               in the event only
     */
    private static boolean holdsWorld(final Object code, final boolean within) {
        try {
            for (Class<?> type = code.getClass(); type != null && type != Object.class; type = type.getSuperclass()) {
                for (final Field field : type.getDeclaredFields()) {
                    if (Modifier.isStatic(field.getModifiers()) || field.getType().isPrimitive()) {
                        continue;
                    }
                    if (World.class.isAssignableFrom(field.getType()) || Location.class.isAssignableFrom(field.getType())) {
                        return true;
                    }
                    field.setAccessible(true);
                    final Object value = field.get(code);
                    if (value instanceof World || value instanceof Location || value instanceof World[]
                        || within && value != null && value.getClass().getName().equals(PERIODICAL) && holdsWorld(value, false)) {
                        return true;
                    }
                }
            }
            return false;
        } catch (final ReflectiveOperationException | RuntimeException | LinkageError e) {
            return true;
        }
    }

    // ---- the script behind a task

    private static final String PERIODICAL = "ch.njol.skript.events.EvtPeriodical";
    /** Of Skript 2.14.3 to 2.16.2: these classes are the same there. */
    private static final Map<String, String> SKRIPT = Map.of(
        "ch.njol.skript.events.EvtPeriodical", "c84df7bcfceeff66", "ch.njol.skript.lang.SkriptEvent", "162258ea05d9bec2",
        "ch.njol.skript.lang.Trigger", "828e690378b7d9b4", "org.skriptlang.skript.lang.script.Script", "eb2608ae2c40b386",
        "ch.njol.skript.config.Config", "0e9c221456602968"
    );

    /** @param name the file, with its folder */
    private record Script(String name) {

        boolean isIn(final Set<String> names) {
            String path = plain(this.name).replace('\\', '/');
            path = path.endsWith(".sk") ? path.substring(0, path.length() - 3) : path;
            final String file = path.substring(path.lastIndexOf('/') + 1);
            return names.contains(path) || names.contains(path + ".sk") || names.contains(file) || names.contains(file + ".sk");
        }
    }

    private static boolean isSkript(final Runnable code) {
        return code.getClass().getName().startsWith("ch.njol.skript.") || code.getClass().getName().startsWith("org.skriptlang.");
    }

    /** @return null if it is not {@code every ...} of a script, or of a Skript that nobody has read */
    @Nullable
    private static Script scriptOf(final Runnable code) {
        if (!code.getClass().isHidden() || !code.getClass().getNestHost().getName().equals(PERIODICAL) || !isKnown(code.getClass().getNestHost().getClassLoader())) {
            return null;
        }
        try {
            for (final Field field : code.getClass().getDeclaredFields()) {
                field.setAccessible(true);
                final Object event = field.get(code);
                if (event != null && event.getClass().getName().equals(PERIODICAL)) {
                    final Field of = event.getClass().getSuperclass().getDeclaredField("trigger");
                    of.setAccessible(true);
                    final Object trigger = of.get(event);
                    final Object script = trigger.getClass().getMethod("getScript").invoke(trigger);
                    final Object config = script.getClass().getMethod("getConfig").invoke(script);
                    return new Script((String) config.getClass().getMethod("getFileName").invoke(config));
                }
            }
        } catch (final ReflectiveOperationException | RuntimeException e) {
            LOGGER.warn("Cannot find the script behind a task", e);
        }
        return null;
    }

    private static boolean isKnown(final ClassLoader loader) {
        if (knownSkript == null) {
            knownSkript = true;
            for (final Map.Entry<String, String> known : SKRIPT.entrySet()) {
                String sum = "missing";
                try (InputStream in = loader.getResourceAsStream(known.getKey().replace('.', '/') + ".class")) {
                    if (in != null) {
                        sum = ClassSum.of(in.readAllBytes());
                    }
                } catch (final java.io.IOException | RuntimeException e) {
                    sum = e.toString();
                }
                if (!sum.equals(known.getValue())) {
                    knownSkript = false;
                    LOGGER.warn("weft.tasks.spread does not know this Skript ({} {}), so it cannot tell which script a task belongs to.{}", known.getKey(), sum,
                        EXCEPT.isEmpty() ? "" : " weft.tasks.spread.except does not work: all scripts stay where they are.");
                    break;
                }
            }
        }
        return knownSkript;
    }

    // ---- for /weft plugins

    /** Main thread. */
    public static List<String> describe() {
        final List<String> lines = new ArrayList<>();
        final long[] times = MinecraftServer.getServer().tickTimes10s.getTimes(); // by number of the tick
        double sum = 0.0;
        double dearest = 0.0;
        long worst = 0L;
        final double[] byPlace = new double[SECOND];
        for (int second = 0; second < times.length / SECOND; ++second) {
            long most = 0L;
            for (int i = 0; i < SECOND; ++i) {
                final long time = times[second * SECOND + i];
                sum += time;
                byPlace[i] += time;
                most = Math.max(most, time);
            }
            dearest += most;
            worst = Math.max(worst, most);
        }
        final int seconds = times.length / SECOND;
        int place = 0;
        for (int i = 1; i < SECOND; ++i) {
            place = byPlace[i] > byPlace[place] ? i : place;
        }
        lines.add(String.format(Locale.ROOT, "Ticks of the last %d seconds: %.1f ms on average, the dearest of each second %.1f, the worst %.1f. Every %dth tick, at its dearest place, takes %.1f.",
            seconds, sum / times.length / 1.0E6, dearest / seconds / 1.0E6, worst / 1.0E6, SECOND, byPlace[place] / seconds / 1.0E6));

        // how many of them run in the same tick
        final Map<String, int[]> plugins = new TreeMap<>();
        for (final BukkitTask pending : Bukkit.getScheduler().getPendingTasks()) {
            try {
                if (pending instanceof final CraftTask task && task.isSync() && (long) PERIOD.invoke(task) >= SHORTEST) {
                    final int[] places = plugins.computeIfAbsent(task.getOwner().getName(), name -> new int[SECOND]);
                    final long period = (long) PERIOD.invoke(task);
                    final long next = (long) NEXT_RUN.invoke(task);
                    if (period % SECOND != 0 && SECOND % period == 0) {
                        for (int i = 0; i < SECOND; i += (int) period) {
                            ++places[(int) Math.floorMod(next + i, SECOND)];
                        }
                    } else {
                        ++places[(int) Math.floorMod(next, SECOND)];
                    }
                }
            } catch (final ReflectiveOperationException e) {
                throw new IllegalStateException(e);
            }
        }
        plugins.entrySet().removeIf(entry -> Arrays.stream(entry.getValue()).max().getAsInt() < 5);
        plugins.forEach((plugin, places) -> lines.add("Repeating tasks of " + plugin + " by tick of the second: " + Arrays.toString(places)
            + (PLUGINS.contains(plugin.toLowerCase(Locale.ROOT)) ? "" : ", see -Dweft.tasks.spread=" + plugin)));

        synchronized (TaskSpread.class) {
            announce();
            MOVED.removeIf(moved -> !Bukkit.getScheduler().isQueued(moved.id));
            for (final Moved moved : MOVED) {
                lines.add("  " + moved.plugin + " " + moved.name + ", every " + moved.period + " ticks: starts " + moved.by + " later");
            }
        }
        return lines;
    }
}
