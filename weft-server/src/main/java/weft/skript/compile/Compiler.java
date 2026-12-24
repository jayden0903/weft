package weft.skript.compile;

import com.mojang.logging.LogUtils;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.ref.WeakReference;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import net.minecraft.server.MinecraftServer;
import org.objectweb.asm.ClassTooLargeException;
import org.objectweb.asm.MethodTooLargeException;
import org.slf4j.Logger;
import weft.Verify;
import weft.Weft;
import weft.skript.SkriptPatches;

/**
 * Turns triggers that run often into Java code, on a thread of its own. What cannot become code stays as it is.
 *
 * <p>The code belongs to its trigger alone and goes with it when the script is loaded again.</p>
 */
public final class Compiler {

    private static final Logger LOGGER = LogUtils.getLogger();
    /** After so many runs... */
    private static final int RUNS = Integer.getInteger("weft.skript.code.runs", 200);
    /** ...or after three that took so long together. */
    private static final long NANOS = Long.getLong("weft.skript.code.micros", 500L) * 1000L;
    /** At once, in the middle of the run that asks for it. For tests. */
    static final boolean AT_ONCE = Boolean.getBoolean("weft.skript.code.wait");
    static final boolean TELL = Boolean.getBoolean("weft.skript.code.log");
    /** The JVM never compiles a method with more than 8000 bytes, which makes it slower than the tree. */
    private static final int LARGEST = 7900;
    /** For all code that is in use at the same time. An addon could make triggers without end. */
    private static final int MOST_BYTES = Integer.getInteger("weft.skript.code.megabytes", 32) << 20;

    /** Code goes with its trigger, so this does not hold it. */
    private record Used(WeakReference<Code> code, int bytes) {
    }

    private static final List<Used> USED = new ArrayList<>();

    private static final LinkedBlockingQueue<Object> WAITING = new LinkedBlockingQueue<>(4096);
    private static Thread thread;

    private static int made;
    private static int kept;
    private static long bytes;
    private static long nanos;

    static {
        if (TELL) {
            Runtime.getRuntime().addShutdownHook(new Thread(() -> new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true)
                .println("[Weft] asked first:" + Still.report())));
        }
        if (Weft.VERIFY) {
            // the log is closed by then
            Runtime.getRuntime().addShutdownHook(new Thread(() -> new java.io.PrintStream(new java.io.FileOutputStream(java.io.FileDescriptor.out), true)
                .println("[weft-verify] Skript: " + report() + ", " + Verify.json())));
        }
    }

    private Compiler() {
    }

    /** Whether a trigger that ran so often and for so long is worth it. */
    public static boolean isDue(final int runs, final long nanos) {
        return (runs + 1 >= RUNS || runs >= 3 && nanos >= NANOS) && SkriptPatches.COMPILED.enabled();
    }

    /** @param trigger of Skript, whose code field is written when the code is there */
    public static void request(final Object trigger) {
        if (AT_ONCE) {
            compile(trigger);
            return;
        }
        if (WAITING.offer(trigger)) {
            synchronized (WAITING) {
                if (thread == null || !thread.isAlive()) {
                    thread = Thread.ofPlatform().daemon().name("Weft Skript compiler").priority(Thread.MIN_PRIORITY).unstarted(Compiler::work);
                    thread.start();
                }
            }
        }
    }

    /** Looks for the functions that the code calls as before because they had not been called yet, and makes the code again. */
    private static void find(final Object trigger, final Collection<Object> references) {
        final WeakReference<Object> of = new WeakReference<>(trigger);
        MinecraftServer.getServer().execute(() -> {
            final Object still = of.get();
            boolean found = false;
            for (final Object reference : still == null ? List.of() : references) {
                found |= Tree.call(reference, "function") != null;
            }
            if (found) {
                request(still);
            }
        });
    }

    private static void work() {
        while (true) {
            final Object trigger;
            try {
                // the thread's stack must not hold the last trigger for long, nor the thread the plugin
                trigger = WAITING.poll(5L, TimeUnit.SECONDS);
            } catch (final InterruptedException e) {
                return;
            }
            if (trigger != null) {
                compile(trigger);
                continue;
            }
            synchronized (WAITING) {
                if (!WAITING.isEmpty()) {
                    continue;
                }
                thread = null;
            }
            // not above: the server thread may want the same lock, and this thread is the last to get a processor
            LOGGER.info("[Weft] Skript: {}", report());
            return;
        }
    }

    /** One line for the log. */
    public static synchronized String report() {
        return made + " triggers run as Java code (" + bytes / 1024 + " KiB, made in " + nanos / 1_000_000 + " ms), " + kept + " stay as they are";
    }

    private static synchronized void compile(final Object trigger) {
        final long start = System.nanoTime();
        try {
            if (bytes > MOST_BYTES) {
                USED.removeIf(used -> {
                    final boolean gone = used.code.refersTo(null);
                    bytes -= gone ? used.bytes : 0;
                    return gone;
                });
            }
            if (bytes > MOST_BYTES) {
                ++kept;
                return;
            }
            // an addon can have a kind of trigger of its own, and may run it in its own way
            final ClassLoader skript = type(trigger).getClassLoader();
            if (trigger.getClass().getClassLoader() != skript) {
                ++kept;
                return;
            }
            final boolean insensitive = insensitive(skript);
            final Writer writer = new Writer(trigger, insensitive);
            if (writer.isEmpty()) {
                ++kept;
                return;
            }
            final MethodHandles.Lookup lookup = (MethodHandles.Lookup) lookup(trigger).invoke(null);
            Still still = null;
            if (SkriptPatches.STILL.enabled()) {
                final Hands hands = hands(lookup);
                writer.hands = hands;
                writer.guard(hands);
                still = isMove(trigger) && !hasDefaults(trigger) ? Still.of(hands, Parts.trigger(writer), Writer.describe(trigger), false, insensitive) : null;
            }
            final Writer.Made code;
            try {
                code = writer.make();
            } catch (final MethodTooLargeException | ClassTooLargeException e) {
                ++kept;
                if (TELL) {
                    LOGGER.info("[Weft] {}: too long by far", Writer.describe(trigger));
                }
                return;
            }
            if (code.size() > LARGEST) {
                ++kept;
                if (TELL) {
                    LOGGER.info("[Weft] {}: too long, {} bytes", Writer.describe(trigger), code.size());
                }
                return;
            }
            final MethodHandles.Lookup hidden = lookup.defineHiddenClassWithClassData(code.file(), code.constants(), true);
            final Code made = (Code) hidden.findConstructor(hidden.lookupClass(), MethodType.methodType(void.class)).invoke();
            made.answers = writer.answers();
            set(trigger, lookup, "weft$still", still);
            set(trigger, lookup, "weft$code", made);
            if (still != null) {
                Still.add(trigger, still);
            }
            if (!writer.missing.isEmpty() && !AT_ONCE) {
                find(trigger, writer.missing);
            }
            ++Compiler.made;
            bytes += code.file().length;
            USED.add(new Used(new WeakReference<>(made), code.file().length));
            if (TELL) {
                LOGGER.info("[Weft] {}: {} bytes, {} parts, as before {}{}{}{}", Writer.describe(trigger), code.size(), writer.known, writer.asBefore,
                    still == null ? "" : ", asked first", writer.guards.isEmpty() ? "" : ", asked first for each player", made.answers == null ? "" : ", remembers its answers");
            }
        } catch (final Throwable e) {
            ++kept;
            if (TELL || Weft.VERIFY || kept < 5) {
                LOGGER.warn("[Weft] a trigger of Skript stays as it is: {}", describe(trigger), e);
            }
        } finally {
            nanos += System.nanoTime() - start;
        }
    }

    private static void set(final Object trigger, final MethodHandles.Lookup lookup, final String name, final Object value) throws ReflectiveOperationException {
        final Field field = type(trigger).getDeclaredField(name);
        field.setAccessible(true);
        MethodHandles.privateLookupIn(type(trigger), lookup).unreflectVarHandle(field).setRelease(trigger, value);
    }

    /** Whether the script says what its variables are when they are not set. Then its triggers never run as code. */
    static boolean hasDefaults(final Object trigger) {
        final Object script = Tree.get(trigger, "script");
        try {
            return script != null && Tree.call(script, "getData", Class.forName("ch.njol.skript.structures.StructVariables$DefaultVariables", true, type(trigger).getClassLoader())) != null;
        } catch (final ClassNotFoundException e) {
            return true;
        }
    }

    /** The trigger of a player who moves or turns. */
    private static boolean isMove(final Object trigger) {
        final Object event = Tree.get(trigger, "event");
        return event != null && event.getClass().getClassLoader() == trigger.getClass().getClassLoader() && event.getClass().getName().equals("ch.njol.skript.events.EvtMove");
    }

    private static WeakReference<Hands> hands = new WeakReference<>(null);
    private static WeakReference<Class<?>> handsOf = new WeakReference<>(null);

    /** Only under the lock of this class. */
    private static Hands hands(final MethodHandles.Lookup lookup) throws ReflectiveOperationException {
        Hands found = handsOf.get() == lookup.lookupClass() ? hands.get() : null;
        if (found == null) {
            found = new Hands(lookup);
            hands = new WeakReference<>(found);
            handsOf = new WeakReference<>(lookup.lookupClass());
        }
        return found;
    }

    private static String describe(final Object trigger) {
        try {
            return Writer.describe(trigger);
        } catch (final RuntimeException e) {
            return trigger.getClass().toString();
        }
    }

    private static Class<?> type(final Object trigger) {
        Class<?> type = trigger.getClass();
        while (!type.getName().equals("ch.njol.skript.lang.Trigger")) {
            type = type.getSuperclass();
        }
        return type;
    }

    private static java.lang.reflect.Method lookup(final Object trigger) throws NoSuchMethodException {
        return type(trigger).getMethod("weft$lookup");
    }

    private static boolean insensitive(final ClassLoader skript) throws ReflectiveOperationException {
        return Class.forName("ch.njol.skript.variables.Variables", true, skript).getField("caseInsensitiveVariables").getBoolean(null);
    }

}
