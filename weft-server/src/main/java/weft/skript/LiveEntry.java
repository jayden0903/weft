package weft.skript;

import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;

/** Finds the entry of a tree map that can still be written to after the search. */
public final class LiveEntry {

    private static final boolean WORKS = works();

    private LiveEntry() {
    }

    /** @return the entry, or null if there is none or this Java does not hand it out */
    public static Map.Entry<String, Object> find(final TreeMap<String, Object> map, final String key) {
        if (!WORKS) {
            return null;
        }
        final Iterator<Map.Entry<String, Object>> entries = map.tailMap(key, true).entrySet().iterator();
        if (entries.hasNext()) {
            final Map.Entry<String, Object> entry = entries.next();
            if (java.util.Objects.equals(key, entry.getKey())) {
                return entry;
            }
        }
        return null;
    }

    private static boolean works() {
        try {
            final TreeMap<String, Object> map = new TreeMap<>();
            map.put("a", 1);
            map.put("b", 2);
            final Map.Entry<String, Object> entry = map.tailMap("a", true).entrySet().iterator().next();
            for (int i = 0; i < 100; ++i) {
                map.put("a" + i, i);
            }
            entry.setValue(3);
            final boolean there = map.get("a").equals(3);
            map.put("a", 4);
            return there && entry.getValue().equals(4);
        } catch (final RuntimeException e) {
            return false;
        }
    }
}
