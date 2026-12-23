package weft.entity;

import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;
import net.minecraft.server.level.ServerPlayer;

/** {@code PlayerList.players}: Paper's list, but it can tell whether it is still the same. Plugins change it too. */
public final class OnlinePlayers extends CopyOnWriteArrayList<ServerPlayer> {

    private final AtomicInteger version = new AtomicInteger();
    /** Somebody has a view that can change the list without a call of the methods below. */
    private volatile boolean leaked;

    /** Another value whenever the list may have changed, or the level of one of its players. */
    public int version() {
        return this.leaked ? this.version.incrementAndGet() : this.version.get();
    }

    /** Called after the change. */
    public void changed() {
        this.version.incrementAndGet();
    }

    private <T> T changed(final T result) {
        this.changed();
        return result;
    }

    @Override
    public ServerPlayer set(final int index, final ServerPlayer player) {
        return this.changed(super.set(index, player));
    }

    @Override
    public boolean add(final ServerPlayer player) {
        return this.changed(super.add(player));
    }

    @Override
    public void add(final int index, final ServerPlayer player) {
        super.add(index, player);
        this.changed();
    }

    @Override
    public void addFirst(final ServerPlayer player) {
        super.addFirst(player);
        this.changed();
    }

    @Override
    public void addLast(final ServerPlayer player) {
        super.addLast(player);
        this.changed();
    }

    @Override
    public ServerPlayer remove(final int index) {
        return this.changed(super.remove(index));
    }

    @Override
    public ServerPlayer removeFirst() {
        return this.changed(super.removeFirst());
    }

    @Override
    public ServerPlayer removeLast() {
        return this.changed(super.removeLast());
    }

    @Override
    public boolean remove(final Object player) {
        return this.changed(super.remove(player));
    }

    @Override
    public boolean addIfAbsent(final ServerPlayer player) {
        return this.changed(super.addIfAbsent(player));
    }

    @Override
    public boolean removeAll(final Collection<?> players) {
        return this.changed(super.removeAll(players));
    }

    @Override
    public boolean retainAll(final Collection<?> players) {
        return this.changed(super.retainAll(players));
    }

    @Override
    public int addAllAbsent(final Collection<? extends ServerPlayer> players) {
        return this.changed(super.addAllAbsent(players));
    }

    @Override
    public void clear() {
        super.clear();
        this.changed();
    }

    @Override
    public boolean addAll(final Collection<? extends ServerPlayer> players) {
        return this.changed(super.addAll(players));
    }

    @Override
    public boolean addAll(final int index, final Collection<? extends ServerPlayer> players) {
        return this.changed(super.addAll(index, players));
    }

    @Override
    public boolean removeIf(final Predicate<? super ServerPlayer> filter) {
        return this.changed(super.removeIf(filter));
    }

    @Override
    public void replaceAll(final UnaryOperator<ServerPlayer> operator) {
        super.replaceAll(operator);
        this.changed();
    }

    @Override
    public void sort(final Comparator<? super ServerPlayer> order) {
        super.sort(order);
        this.changed();
    }

    @Override
    public List<ServerPlayer> subList(final int from, final int to) {
        this.leaked = true;
        return super.subList(from, to);
    }
}
