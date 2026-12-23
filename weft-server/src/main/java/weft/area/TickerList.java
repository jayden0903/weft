package weft.area;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Iterator;
import java.util.List;
import java.util.ListIterator;
import java.util.function.Consumer;
import java.util.stream.Stream;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.entity.TickingBlockEntity;

/**
 * {@code Level.blockEntityTickers}, which is public. While the level is divided its block entities are in the {@link Tickers} of its areas, and this list shows all of them to
 * whoever looks, in Paper's order: a copy from the moment of the question. The server itself does not ask then.
 */
public final class TickerList extends ArrayList<TickingBlockEntity> {

    private final Level level;

    public TickerList(final Level level) {
        this.level = level;
    }

    /** Null if this list itself is the one. */
    private List<TickingBlockEntity> divided() {
        if (!(this.level instanceof final ServerLevel server) || server.weft$areas == null || !server.weft$areas.isDivided()) {
            return null;
        }
        weft.lane.Lane.reach(server);
        final List<TickingBlockEntity> all = new ArrayList<>();
        for (final Area area : server.weft$areas.all()) {
            all.addAll(area.tickers());
        }
        all.sort(Tickers.ORDER);
        return Collections.unmodifiableList(all);
    }

    @Override
    public int size() {
        if (this.level instanceof final ServerLevel server && server.weft$areas != null && server.weft$areas.isDivided()) {
            int size = 0;
            for (final Area area : server.weft$areas.all()) {
                size += area.tickers().size();
            }
            return size;
        }
        return super.size();
    }

    @Override
    public boolean isEmpty() {
        return this.size() == 0;
    }

    @Override
    public TickingBlockEntity get(final int index) {
        final List<TickingBlockEntity> all = this.divided();
        return all == null ? super.get(index) : all.get(index);
    }

    @Override
    public Iterator<TickingBlockEntity> iterator() {
        final List<TickingBlockEntity> all = this.divided();
        return all == null ? super.iterator() : all.iterator();
    }

    @Override
    public ListIterator<TickingBlockEntity> listIterator() {
        final List<TickingBlockEntity> all = this.divided();
        return all == null ? super.listIterator() : all.listIterator();
    }

    @Override
    public void forEach(final Consumer<? super TickingBlockEntity> action) {
        final List<TickingBlockEntity> all = this.divided();
        if (all == null) {
            super.forEach(action);
        } else {
            all.forEach(action);
        }
    }

    @Override
    public Object[] toArray() {
        final List<TickingBlockEntity> all = this.divided();
        return all == null ? super.toArray() : all.toArray();
    }

    @Override
    public <T> T[] toArray(final T[] array) {
        final List<TickingBlockEntity> all = this.divided();
        return all == null ? super.toArray(array) : all.toArray(array);
    }

    @Override
    public Stream<TickingBlockEntity> stream() {
        final List<TickingBlockEntity> all = this.divided();
        return all == null ? super.stream() : all.stream();
    }

    /** For the server, when it divides the level: the list itself, empty afterwards. */
    List<TickingBlockEntity> takeOwn() {
        final List<TickingBlockEntity> own = new ArrayList<>(super.size());
        final Iterator<TickingBlockEntity> all = super.iterator();
        while (all.hasNext()) {
            own.add(all.next());
        }
        super.clear();
        return own;
    }

    void addOwn(final Collection<TickingBlockEntity> added) {
        super.addAll(added);
        super.sort(Tickers.ORDER);
    }
}
