package weft.state;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import it.unimi.dsi.fastutil.ints.IntSet;
import it.unimi.dsi.fastutil.objects.ObjectCollection;

/**
 * The map it extends, with the same order, which other areas can use while one adds or removes something of its own. For a map that everybody asks now
 * and then, like {@code ChunkMap.entityMap}: while several threads tick each call has the lock of the map, and whoever iterates gets a copy. A copy
 * can not be used to change the map.
 */
public final class SharedIntMap<V> extends Int2ObjectOpenHashMap<V> {

    /** Belongs to whoever iterates over it. */
    private boolean copied;

    @Override
    public V get(final int key) {
        if (Shared.isShared()) {
            synchronized (this) {
                return super.get(key);
            }
        }
        return super.get(key);
    }

    @Override
    public V getOrDefault(final int key, final V otherwise) {
        synchronized (this) {
            return super.getOrDefault(key, otherwise);
        }
    }

    @Override
    public boolean containsKey(final int key) {
        if (Shared.isShared()) {
            synchronized (this) {
                return super.containsKey(key);
            }
        }
        return super.containsKey(key);
    }

    @Override
    public synchronized V put(final int key, final V value) {
        return super.put(key, value);
    }

    @Override
    public synchronized V putIfAbsent(final int key, final V value) {
        return super.putIfAbsent(key, value);
    }

    @Override
    public synchronized V remove(final int key) {
        return super.remove(key);
    }

    @Override
    public synchronized boolean remove(final int key, final Object value) {
        return super.remove(key, value);
    }

    @Override
    public synchronized void clear() {
        super.clear();
    }

    private synchronized SharedIntMap<V> copy() {
        final SharedIntMap<V> copy = (SharedIntMap<V>)super.clone();
        copy.copied = true;
        return copy;
    }

    private boolean needsCopy() {
        return Shared.isShared() && !this.copied;
    }

    @Override
    public ObjectCollection<V> values() {
        return this.needsCopy() ? this.copy().values() : super.values();
    }

    @Override
    public IntSet keySet() {
        return this.needsCopy() ? this.copy().keySet() : super.keySet();
    }

    @Override
    public FastEntrySet<V> int2ObjectEntrySet() {
        return this.needsCopy() ? this.copy().int2ObjectEntrySet() : super.int2ObjectEntrySet();
    }
}
