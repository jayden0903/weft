package weft.skript;

import com.mojang.logging.LogUtils;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * Skript loads its aliases on a thread of its own while the server thread enables Skript's add-ons. An add-on with a language file
 * makes Skript read its languages again, and Skript then empties and fills the articles and the patterns of the entities that the
 * other thread reads at the same time: "Could not load aliases concurrently", and most items are unknown to all scripts.
 *
 * <p>With {@link SkriptPatches#START} those are left alone if the languages say the same as before, which is so for every add-on
 * that only has words of its own. If they say something else, the aliases are finished first. Other tables of Skript have the same
 * weakness in theory (the types that an add-on registers grow a map that the other thread asks), so if the loading ends with a
 * fault all the same, it is done again from the beginning.</p>
 */
public final class AliasLoad {

    /** Longer than any loading takes. Then it goes on as Skript does, so nobody can wait for ever. */
    private static final long MOST_SECONDS = 20L;

    /** How often the aliases are loaded before a fault is a fault. */
    public static final int TRIES = 3;

    private static volatile Future<?> running;

    private AliasLoad() {
    }

    /** The aliases are being loaded until this is done. */
    public static void begins(final Future<?> loading) {
        running = loading;
    }

    /** The aliases are loaded once more. */
    public static void failed(final Throwable fault) {
        final Throwable cause = fault instanceof CompletionException && fault.getCause() != null ? fault.getCause() : fault;
        LogUtils.getLogger().warn("[Weft] Skript could not load its aliases, once more from the beginning: {}", cause.toString());
    }

    /** Waits until nobody loads aliases. How it went is up to Skript, which asks for it as well. */
    public static void await() {
        final Future<?> loading = running;
        if (loading == null || Thread.currentThread() instanceof java.util.concurrent.ForkJoinWorkerThread) {
            return;
        }
        try {
            loading.get(MOST_SECONDS, TimeUnit.SECONDS);
        } catch (final ExecutionException e) {
            // Skript says it
        } catch (final InterruptedException e) {
            Thread.currentThread().interrupt();
            return;
        } catch (final TimeoutException e) {
            LogUtils.getLogger().warn("[Weft] Skript's aliases are still being loaded after {} s, going on without them", MOST_SECONDS);
        }
        running = null;
    }
}
