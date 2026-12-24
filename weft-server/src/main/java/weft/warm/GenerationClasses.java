package weft.warm;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import weft.Switch;

/**
 * The first village, bastion or outpost of a run needs hundreds of classes that nothing has used before: villagers, their behaviour, pieces of structures. Java reads and
 * checks them on the thread that makes the chunk, which stands still for some tenths of a second. Here a thread with the lowest priority does that as soon as the server is up.
 *
 * <p>It only loads and checks them. Their static initializers still run where they would run anyway, so nothing of the server happens here, and two threads
 * can never wait for each other's initializers because of this one.</p>
 */
public final class GenerationClasses {

    private static final Switch SWITCH = Switch.of("generation.classes", true);
    private static final Logger LOGGER = LoggerFactory.getLogger(GenerationClasses.class);

    private GenerationClasses() {
    }

    /** Once, when the server is up. */
    public static void start() {
        if (!SWITCH.enabled()) {
            return;
        }
        final Thread thread = new Thread(GenerationClasses::load, "Weft class loader");
        thread.setDaemon(true);
        thread.setPriority(Thread.MIN_PRIORITY);
        thread.start();
    }

    /** The list comes from scripts/generation-classes.sh. */
    private static void load() {
        final long start = System.nanoTime();
        int loaded = 0;
        try (final BufferedReader lines = new BufferedReader(new InputStreamReader(GenerationClasses.class.getResourceAsStream("/weft/generation-classes.txt"), StandardCharsets.UTF_8))) {
            for (String name; (name = lines.readLine()) != null; ) {
                try {
                    Class.forName(name, false, GenerationClasses.class.getClassLoader()).getDeclaredConstructors(); // asking for its members makes Java check the class
                    ++loaded;
                } catch (final ClassNotFoundException | LinkageError e) {
                    // renamed, or not on this system: whoever needs it will load it or report the error
                }
            }
        } catch (final IOException | RuntimeException e) {
            LOGGER.warn("Could not load the classes of generation ahead", e);
        }
        LOGGER.debug("Loaded {} classes of generation in {} ms", loaded, (System.nanoTime() - start) / 1_000_000L);
    }
}
