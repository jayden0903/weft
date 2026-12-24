package weft.save;

import java.util.function.BiConsumer;
import net.minecraft.nbt.CompoundTag;

/**
 * Less garbage from the threads that write chunks. After an autosave they made 400 MB of it per second, and the collector that comes for it stops the
 * tick as well.
 */
public final class PackInts {

    private static final int BLOCKS = 4096;
    /** For one call of {@code PalettedContainer.pack} at a time, which nothing else can happen in. */
    private static final ThreadLocal<int[]> KEPT = ThreadLocal.withInitial(() -> new int[BLOCKS]);

    private PackInts() {
    }

    /** An array of this length with anything in it: whoever takes it writes to all of it first. */
    public static int[] take(final int size) {
        return size == BLOCKS ? KEPT.get() : new int[size];
    }

    /** Somebody who waits until a chunk can be written and does not look at the data. He needs no copy of it. */
    @FunctionalInterface
    public interface OnlyWaits extends BiConsumer<CompoundTag, Throwable> {
    }
}
