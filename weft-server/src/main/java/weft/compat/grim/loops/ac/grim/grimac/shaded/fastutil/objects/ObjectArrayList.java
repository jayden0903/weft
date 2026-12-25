package weft.compat.grim.loops.ac.grim.grimac.shaded.fastutil.objects;

import java.util.ArrayList;

public class ObjectArrayList<K> extends ArrayList<K> implements ObjectCollection<K> {

    public ObjectArrayList(final int capacity) {
    }

    @Override
    public native boolean add(K element);

    @Override
    public native int size();
}
