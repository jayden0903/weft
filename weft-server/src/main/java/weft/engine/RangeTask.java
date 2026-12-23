package weft.engine;

/**
 * The body of a parallel loop. It runs on several threads at once while the main thread does nothing else, so the world
 * does not change: it may read anything that is safe to read from many threads, and may write only the result slots of
 * its own items.
 *
 * <p>An item that needs something a loop cannot have (a chunk that is not loaded, a block entity) gets a
 * {@link WeftAbort}. The task catches it per item, leaves that item without an answer, and the main thread computes it.</p>
 */
@FunctionalInterface
public interface RangeTask {

    void run(int from, int to);
}
