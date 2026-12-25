package weft.compat.grim.loops.ac.grim.grimac.shaded.fastutil.ints;

import weft.compat.grim.loops.ac.grim.grimac.shaded.fastutil.objects.ObjectCollection;

public class Int2ObjectOpenHashMap<V> {

    public native int size();

    public native V get(int key);

    public native ObjectCollection<V> values();
}
