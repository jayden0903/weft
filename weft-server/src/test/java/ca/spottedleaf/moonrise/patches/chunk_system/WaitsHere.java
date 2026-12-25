package ca.spottedleaf.moonrise.patches.chunk_system;

import java.util.concurrent.atomic.AtomicBoolean;
import weft.engine.Nap;

/** Waits for a chunk where the chunk system would, as a stack shows it. */
public final class WaitsHere {

    private WaitsHere() {
    }

    public static void until(final AtomicBoolean over) {
        while (!over.get()) {
            Nap.forChunk("a chunk", over::get, 1_000_000_000L);
        }
    }
}
