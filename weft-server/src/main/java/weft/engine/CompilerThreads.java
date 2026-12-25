package weft.engine;

import com.mojang.logging.LogUtils;
import com.sun.jna.Function;
import java.io.IOException;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashSet;
import java.util.Set;
import org.slf4j.Logger;
import weft.Switch;

/**
 * The threads with which Java translates methods into fast machine code, and those that look for garbage beside the server, give way to the threads that players
 * wait for, on Linux.
 *
 * <p>Java starts as many of them as it thinks good for the number of processors, and in the first minutes after the start, and whenever many players come at once, each
 * of them wants a whole one. With four processors that is up to half of the machine, just when the tick and the network threads need it most. With a lower priority they get
 * what is left, and a smaller share if nothing is. Nothing waits for them: until the fast code is there, the slower one runs.</p>
 *
 * <p>G1 marks what is still needed while the server goes on. On four processors one thread does it, for two to four seconds without a break, and in a crowd every
 * quarter of a minute: the answers to all players came late just then. It gets half of the weight ("gcnice"), so that this work is spread over more time. Less would be a
 * risk: if the memory is full before it has come to an end, everything stands still. The threads that work while the server stands still are not touched.</p>
 *
 * <p>Of the compiler only those that make the best code ("C2") are changed: the others are done in a moment, and without them everything would be interpreted. Java starts and
 * ends these threads as it needs them, so a thread of its own looks for new ones now and then. It starts when the server does its first tick; until then
 * nobody waits. Only threads of this process are touched. An administrator who has given the server a priority of his own finds these the same steps below it.</p>
 */
public final class CompilerThreads {

    public static final Switch SWITCH = Switch.of("compilernice", true);
    private static final Switch COLLECTOR = Switch.of("gcnice", true);

    /** Ten steps, a tenth of the weight, as with the threads that load and generate chunks: they still get enough to leave a lock again that somebody else wants. */
    private static final int STEPS = Integer.getInteger("weft.compilernice.steps", 10);
    private static final int COLLECTOR_STEPS = Integer.getInteger("weft.gcnice.steps", 3); // half of the weight
    private static final long PAUSE = 2_000L; // ms
    private static final int PRIO_PROCESS = 0; // on Linux this is one thread
    private static final Path THREADS = Path.of("/proc/self/task");
    private static final String COMPILER_NAME = "C2 CompilerThre"; // the kernel keeps 15 letters
    private static final String COLLECTOR_NAME = "G1 Conc#";

    private static final Logger LOGGER = LogUtils.getLogger();

    private CompilerThreads() {
    }

    public static void start() {
        if (!SWITCH.enabled() && !COLLECTOR.enabled() || !System.getProperty("os.name").equals("Linux")) {
            return;
        }
        final Thread thread = new Thread(CompilerThreads::run, "Weft Compiler Threads");
        thread.setDaemon(true);
        thread.start();
    }

    private static void run() {
        try {
            final Function get = Function.getFunction("c", "getpriority");
            final Function set = Function.getFunction("c", "setpriority");
            final int own = get.invokeInt(new Object[] {PRIO_PROCESS, 0}); // this thread has the one of the process
            Set<String> known = new HashSet<>();
            Set<String> seen = new HashSet<>();
            while (true) {
                final Set<String> knownNow = new HashSet<>();
                final Set<String> seenNow = new HashSet<>();
                try (DirectoryStream<Path> threads = Files.newDirectoryStream(THREADS)) {
                    for (final Path thread : threads) {
                        final String id = thread.getFileName().toString();
                        // Looked at twice: a thread that has only just begun has no name of its own yet.
                        (known.contains(id) || seen.contains(id) ? knownNow : seenNow).add(id);
                        // One that was started by one with a lower priority has it already. To set it again does no harm.
                        final int steps = known.contains(id) ? 0 : steps(name(thread));
                        if (steps > 0 && set.invokeInt(new Object[] {PRIO_PROCESS, Integer.parseInt(id), Math.min(19, own + steps)}) != 0) {
                            LOGGER.info("[weft] The compiler threads keep their priority: the system does not allow another one");
                            return;
                        }
                    }
                }
                known = knownNow;
                seen = seenNow;
                Thread.sleep(PAUSE);
            }
        } catch (final InterruptedException ignored) {
            // the server stops
        } catch (final Throwable thrown) { // no JNA, no such file: then they stay as they are
            LOGGER.info("[weft] The compiler threads keep their priority: {}", thrown.toString());
        }
    }

    private static int steps(final String name) {
        return name.startsWith(COMPILER_NAME) ? SWITCH.enabled() ? STEPS : 0 : name.startsWith(COLLECTOR_NAME) && COLLECTOR.enabled() ? COLLECTOR_STEPS : 0;
    }

    private static String name(final Path thread) {
        try {
            return Files.readString(thread.resolve("comm"));
        } catch (final IOException e) {
            return ""; // it has ended
        }
    }
}
