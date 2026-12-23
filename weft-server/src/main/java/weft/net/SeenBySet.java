package weft.net;

import it.unimi.dsi.fastutil.objects.ObjectIterator;
import it.unimi.dsi.fastutil.objects.ReferenceOpenHashSet;
import java.util.Set;
import net.minecraft.network.protocol.Packet;
import net.minecraft.server.network.ServerPlayerConnection;

/**
 * The viewers of a tracked entity. It tells the tracker when somebody changes them, so that the tracker need not look
 * at them. Plugins do: some take a viewer out to make the server send the entity again.
 */
public final class SeenBySet extends ReferenceOpenHashSet<ServerPlayerConnection> {

    private final TrackedViewers owner;

    private SeenBySet(final TrackedViewers owner) {
        this.owner = owner;
    }

    /** What a {@code TrackedEntity} uses for its viewers. */
    public static Set<ServerPlayerConnection> create(final TrackedViewers owner) {
        return ViewTracker.enabled() ? new SeenBySet(owner) : new ReferenceOpenHashSet<>();
    }

    /** Whether this set tells the tracker about every change. */
    static boolean reportsTo(final TrackedViewers owner, final Set<ServerPlayerConnection> viewers) {
        return viewers instanceof final SeenBySet set && set.owner == owner;
    }

    /**
     * Sends the packet to everyone without an iterator.
     *
     * @return false if the caller has to do it, because the set is not one of these
     */
    public static boolean send(final Packet<?> packet, final Set<ServerPlayerConnection> viewers) {
        if (!(viewers instanceof final SeenBySet set)) {
            return false;
        }
        final Object[] keys = set.key;
        for (int i = set.n - 1, left = set.size; left > 0 && i >= 0; --i) {
            if (keys[i] != null) {
                --left;
                ((ServerPlayerConnection) keys[i]).send(packet);
            }
        }
        return true;
    }

    /** {@link TrackerBatch#offer} for everyone, without an iterator. */
    void offer(final SharedPacket packet) {
        final Object[] keys = this.key;
        for (int i = this.n - 1, left = this.size; left > 0 && i >= 0; --i) {
            if (keys[i] != null) {
                --left;
                TrackerBatch.offer((ServerPlayerConnection) keys[i], packet);
            }
        }
    }

    @Override
    public boolean add(final ServerPlayerConnection connection) {
        final boolean added = super.add(connection);
        if (added) {
            this.owner.weft$forget();
        }
        return added;
    }

    @Override
    public boolean remove(final Object connection) {
        final boolean removed = super.remove(connection);
        if (removed) {
            this.owner.weft$forget();
        }
        return removed;
    }

    @Override
    public void clear() {
        this.owner.weft$forget();
        super.clear();
    }

    // What the collection framework offers beyond these three goes through them or through the iterator.
    @Override
    public ObjectIterator<ServerPlayerConnection> iterator() {
        final ObjectIterator<ServerPlayerConnection> iterator = super.iterator();
        return new ObjectIterator<>() {
            @Override
            public boolean hasNext() {
                return iterator.hasNext();
            }

            @Override
            public ServerPlayerConnection next() {
                return iterator.next();
            }

            @Override
            public void remove() {
                SeenBySet.this.owner.weft$forget();
                iterator.remove();
            }
        };
    }
}
