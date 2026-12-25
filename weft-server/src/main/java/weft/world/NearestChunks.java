package weft.world;

import it.unimi.dsi.fastutil.longs.LongComparator;
import it.unimi.dsi.fastutil.longs.LongHeapPriorityQueue;
import java.util.Arrays;
import weft.Switch;
import weft.Verify;
import weft.Weft;

/**
 * A queue of the chunk loader: the nearest chunk first. Paper calculates both distances from the coordinates each time that two chunks are compared, here a chunk brings its distance with it. The steps are
 * those of fastutil's heap, so chunks that are equally near come out in the same order.
 *
 * <p>The player's chunk must not change as long as there is something in it. The loader empties its queues before.</p>
 */
public final class NearestChunks extends LongHeapPriorityQueue {

    private static final Switch SWITCH = Switch.of("chunkloader.nearest", true);

    /** How far a chunk is from the player. */
    public interface Distance {
        int of(long chunk);
    }

    private final Distance distance;
    private int[] distances = {};
    /** Whether the distances are in use. Changes only while the queue is empty. */
    private boolean near;
    private final LongHeapPriorityQueue original; // only to verify

    private NearestChunks(final Distance distance, final LongComparator comparator) {
        super(comparator);
        this.distance = distance;
        this.original = Weft.VERIFY ? new LongHeapPriorityQueue(comparator) : null;
    }

    /** @param comparator compares the same distance */
    public static LongHeapPriorityQueue create(final Distance distance, final LongComparator comparator) {
        return SWITCH.enabled() ? new NearestChunks(distance, comparator) : new LongHeapPriorityQueue(comparator);
    }

    @Override
    public void enqueue(final long chunk) {
        if (this.size == 0) {
            this.near = SWITCH.on();
        }
        if (!this.near) {
            super.enqueue(chunk);
            return;
        }
        if (this.size == this.heap.length || this.size == this.distances.length) {
            final int length = Math.max(16, this.size * 2);
            this.heap = Arrays.copyOf(this.heap, length);
            this.distances = Arrays.copyOf(this.distances, length);
        }
        final long[] heap = this.heap;
        final int[] distances = this.distances;
        final int far = this.distance.of(chunk);
        int at = this.size++;
        while (at != 0) {
            final int parent = at - 1 >>> 1;
            if (distances[parent] <= far) {
                break;
            }
            heap[at] = heap[parent];
            distances[at] = distances[parent];
            at = parent;
        }
        heap[at] = chunk;
        distances[at] = far;
        if (this.original != null) {
            this.original.enqueue(chunk);
        }
    }

    @Override
    public long dequeueLong() {
        if (!this.near) {
            return super.dequeueLong();
        }
        final long first = this.firstLong();
        final long[] heap = this.heap;
        final int[] distances = this.distances;
        final int size = --this.size;
        final long last = heap[size];
        final int far = distances[size];
        int at = 0;
        for (int child; (child = (at << 1) + 1) < size; at = child) {
            if (child + 1 < size && distances[child + 1] < distances[child]) {
                ++child;
            }
            if (far <= distances[child]) {
                break;
            }
            heap[at] = heap[child];
            distances[at] = distances[child];
        }
        heap[at] = last;
        distances[at] = far;
        if (this.original != null) {
            Verify.check("chunkloader.nearest", this.original.dequeueLong() == first && this.original.size() == size, () -> "another chunk is next");
        }
        return first;
    }

    @Override
    public void clear() {
        super.clear();
        if (this.original != null) { // empty as well if the distances are not in use
            this.original.clear();
        }
    }

    @Override
    public void changed() {
        throw new UnsupportedOperationException();
    }
}
