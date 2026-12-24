package weft.skript.code.ch.njol.skript.variables;

import java.util.HashMap;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import weft.Verify;
import weft.Weft;
import weft.compat.ClassTemplate.Add;
import weft.compat.ClassTemplate.Replace;
import weft.skript.Changes;
import weft.skript.LiveEntry;
import weft.skript.Name;
import weft.skript.Names;
import weft.skript.Place;
import weft.skript.SkriptPatches;

final class VariablesMap {

    HashMap<String, Object> hashMap;
    TreeMap<String, Object> treeMap;

    /**
     * Only the map of global variables has this: what changed, by the first part of the name. All names with a single
     * part have their entries in the same tree, so they are counted together, under "::".
     */
    @Add
    private volatile ConcurrentHashMap<String, Changes> weft$changes;
    /** The tree of these local variables is not filled yet. Then all names have one part, and the hash map has all values. */
    @Add
    boolean weft$treeLater;
    /**
     * Whether a name like "a::" was ever written, which has the place of "a" in the tree and one of its own in the map. From
     * then on the value of a name in the map says nothing about the tree.
     */
    @Add
    volatile boolean weft$apart;

    private native Object weft$getVariable(String name);

    private native VariablesMap weft$copy();

    native void deleteFromHashMap(String parent, TreeMap<String, Object> current);

    private native void weft$setVariable(String name, Object value);

    @Replace
    Object getVariable(final String name) {
        if (this.weft$treeLater && name.endsWith("*")) {
            this.weft$fillTree();
        }
        return this.weft$getVariable(name);
    }

    @Replace
    public VariablesMap copy() {
        this.weft$fillTree();
        return this.weft$copy();
    }

    @Replace
    void setVariable(final String name, final Object value) {
        if (!SkriptPatches.NAMES.on()) {
            final String[] parts = Names.split(name);
            this.weft$fillTree();
            this.weft$apart |= !Names.exact(name, parts);
            this.weft$changed(parts);
            this.weft$setVariable(name, value);
            this.weft$changed(parts);
            return;
        }
        final String[] parts = Names.split(name);
        this.weft$put(name, name.endsWith("*"), Names.exact(name, parts), parts, value);
    }

    @Add
    private void weft$fillTree() {
        if (this.weft$treeLater) {
            this.weft$treeLater = false;
            this.treeMap.putAll(this.hashMap);
        }
    }

    // --- places of global variables

    /** null: there are too many already. A write makes room then; a read cannot, others read at the same time. */
    @Add
    Changes weft$changes(final Name name) {
        final Changes known = name.changes;
        if (known != null && !known.over) {
            return known;
        }
        ConcurrentHashMap<String, Changes> all = this.weft$changes;
        if (all == null) {
            synchronized (this) {
                all = this.weft$changes;
                if (all == null) {
                    this.weft$changes = all = new ConcurrentHashMap<>();
                }
            }
        }
        final String first = name.parts.length == 1 ? "::" : name.parts[0];
        final Changes changes = all.size() < Changes.MOST ? all.computeIfAbsent(first, part -> new Changes()) : all.get(first);
        name.changes = changes;
        return changes;
    }

    /** Below this name anything may have changed. */
    @Add
    void weft$changed(final String[] parts) {
        final ConcurrentHashMap<String, Changes> all = this.weft$changes;
        if (all == null || parts.length == 0) {
            return;
        }
        if (parts[0].equals("*")) {
            for (final Changes changes : all.values()) {
                changes.removed();
                ++changes.additions;
                changes.wrote(-1);
            }
            return;
        }
        for (int i = 0; i < 2; ++i) {
            final Changes changes = all.get(i == 0 ? parts[0] : "::");
            if (changes != null) {
                changes.removed();
                ++changes.additions;
                changes.wrote(-1);
            }
        }
    }

    /** Something below this first part has another value now, or will have. */
    @Add
    void weft$wrote(final String[] parts) {
        final ConcurrentHashMap<String, Changes> all = this.weft$changes;
        if (all != null && parts.length != 0) {
            final Changes changes = all.get(parts.length == 1 ? "::" : parts[0]);
            if (changes != null) {
                changes.wrote(Changes.stripe(parts));
            }
        }
    }

    /** @param depth of the tree that lost an entry, or one of whose entries became a list or stopped being one */
    @Add
    private void weft$removed(final String[] parts, final int depth) {
        final ConcurrentHashMap<String, Changes> all = this.weft$changes;
        if (all != null) {
            Changes changes = all.get(parts[0]);
            if (changes != null) {
                changes.removed();
                changes.wrote(depth == 0 ? -1 : Changes.stripe(parts));
            }
            if (depth == 0 && (changes = all.get("::")) != null) {
                changes.removed();
                changes.wrote(-1);
            }
        }
    }

    @Add
    private void weft$added(final String name) {
        final ConcurrentHashMap<String, Changes> all = this.weft$changes;
        if (all != null) {
            final int end = name.indexOf("::");
            final Changes changes = all.get(end < 0 ? "::" : name.substring(0, end));
            if (changes != null) {
                ++changes.additions;
            }
        }
    }

    @Add
    Object weft$get(final Name name) {
        if (!name.star) {
            return this.hashMap.get(name.low);
        }
        this.weft$fillTree();
        Object found = this.treeMap;
        for (final String part : name.parts) {
            if (part.equals("*")) {
                return found;
            }
            found = ((Map<?, ?>) found).get(part);
            if (!(found instanceof Map)) {
                return null;
            }
        }
        return null;
    }

    /** For the global variables: one that was found before is read where it was. */
    @Add
    Object weft$getGlobal(final Name name) {
        if (!name.single) {
            return this.weft$get(name);
        }
        final Changes changes = this.weft$changes(name);
        if (changes == null) {
            return this.hashMap.get(name.low);
        }
        final Place place = name.place;
        if (place != null && place.changes == changes) {
            final Map.Entry<String, Object> entry = place.entry();
            if (entry != null) {
                final Object value = entry.getValue();
                if (Weft.VERIFY) {
                    Verify.check("skript.names", value == this.hashMap.get(name.low), () -> "place of " + name.low);
                }
                return value;
            }
            if (place.none()) {
                if (Weft.VERIFY) {
                    Verify.check("skript.names", this.hashMap.get(name.low) == null, () -> "no place of " + name.low);
                }
                return null;
            }
        }
        final Object value = this.hashMap.get(name.low);
        if (value == null) {
            if (name.additions == changes.additions) {
                name.place = new Place(changes, null, changes.additions);
            } else {
                name.additions = changes.additions;
            }
        } else {
            this.weft$look(name, changes, value);
        }
        return value;
    }

    /** For the global variables: an existing one is written where it was found the last time. */
    @Add
    void weft$setGlobal(final Name name, final Object value) {
        if (value != null && name.single) {
            final Changes changes = this.weft$changes(name);
            final Place place = name.place;
            final Map.Entry<String, Object> entry = place != null && place.changes == changes ? place.entry() : null;
            if (entry != null) {
                this.hashMap.put(name.low, value);
                entry.setValue(value);
                changes.wrote(name.stripe);
                if (Weft.VERIFY) {
                    Verify.check("skript.names", this.weft$inTree(name.parts) == value, () -> "place in the tree of " + name.low);
                }
                return;
            }
            this.weft$put(name.low, false, true, name.parts, value);
            if (changes != null) {
                this.weft$look(name, changes, value);
            } else {
                this.weft$changes.values().forEach(Changes::end);
                this.weft$changes.clear();
            }
            return;
        }
        this.weft$put(name.low, name.star, name.exact, name.parts, value);
    }

    /** Looks for the place of a value, if this is the second time without a removal. So scripts that remove all the time do not pay for it. */
    @Add
    private void weft$look(final Name name, final Changes changes, final Object value) {
        if (name.removals != changes.removals) {
            name.removals = changes.removals;
            return;
        }
        final Map.Entry<String, Object> entry = this.weft$entry(name.parts, value);
        if (entry != null) {
            name.place = new Place(changes, entry, changes.removals);
        }
    }

    @Add
    @SuppressWarnings("unchecked")
    private Map.Entry<String, Object> weft$entry(final String[] parts, final Object value) {
        TreeMap<String, Object> tree = this.treeMap;
        Map.Entry<String, Object> entry = null;
        for (int i = 0; i < parts.length; ++i) {
            entry = LiveEntry.find(tree, parts[i]);
            if (entry == null) {
                return null;
            }
            if (entry.getValue() instanceof TreeMap) {
                tree = (TreeMap<String, Object>) entry.getValue();
                if (i == parts.length - 1) {
                    if (i == 0) {
                        // depends on two counts
                        return null;
                    }
                    // a list that has a value of its own as well
                    entry = LiveEntry.find(tree, null);
                }
            } else if (i != parts.length - 1) {
                return null;
            }
        }
        return entry != null && entry.getValue() == value ? entry : null;
    }

    @Add
    Object weft$inTree(final String[] parts) {
        Object found = this.treeMap;
        for (final String part : parts) {
            if (!(found instanceof final TreeMap<?, ?> tree)) {
                return null;
            }
            found = tree.get(part);
        }
        return found instanceof final TreeMap<?, ?> tree ? tree.get(null) : found;
    }

    /** What Skript's own setVariable does, with the name in its parts already. */
    @Add
    void weft$put(final String name, final boolean star, final boolean exact, final String[] parts, final Object value) {
        this.weft$write(name, star, exact, parts, value);
        this.weft$wrote(parts);
    }

    @Add
    @SuppressWarnings("unchecked")
    private void weft$write(final String name, final boolean star, final boolean exact, final String[] parts, final Object value) {
        boolean noTree = false;
        if (this.weft$treeLater) {
            noTree = !star && exact && parts.length == 1;
            if (!noTree) {
                this.weft$fillTree();
            }
        }
        if (!star) {
            if (value == null) {
                this.hashMap.remove(name);
            } else if (this.hashMap.put(name, value) == null) {
                this.weft$added(name);
            }
        }
        if (noTree) {
            return;
        }
        if (!exact) {
            // goes to the place of another name in the tree, but not in the map
            this.weft$apart = true;
            this.weft$changed(parts);
        }
        TreeMap<String, Object> tree = this.treeMap;
        final int last = parts.length - 1;
        for (int i = 0; i <= last; ++i) {
            final String part = parts[i];
            if (i == last && value != null) {
                // nearly always a value or nothing is there, then this is one search in place of two
                final Object before = tree.put(part, value);
                if (before instanceof TreeMap) {
                    tree.put(part, before);
                    ((TreeMap<String, Object>) before).put(null, value);
                }
                return;
            }
            final Object there = tree.get(part);
            if (there == null) {
                if (value != null) {
                    // a new list, of the kind that this version of Skript makes
                    this.weft$setVariable(name, value);
                }
                return;
            } else if (there instanceof TreeMap) {
                final TreeMap<String, Object> child = (TreeMap<String, Object>) there;
                if (i == last) {
                    this.weft$removed(parts, i);
                    child.remove(null);
                    this.weft$removed(parts, i);
                    return;
                }
                if (i == last - 1 && parts[last].equals("*")) {
                    final StringBuilder path = new StringBuilder(parts[0]);
                    for (int j = 1; j <= i; ++j) {
                        path.append("::").append(parts[j]);
                    }
                    this.weft$removed(parts, i);
                    this.deleteFromHashMap(path.toString(), child);
                    final Object own = child.get(null);
                    if (own == null) {
                        tree.remove(part);
                    } else {
                        tree.put(part, own);
                    }
                    this.weft$removed(parts, i);
                    return;
                }
                tree = child;
            } else if (i == last) {
                this.weft$removed(parts, i);
                tree.remove(part);
                this.weft$removed(parts, i);
                return;
            } else {
                if (value != null) {
                    // becomes a list
                    this.weft$removed(parts, i);
                    this.weft$setVariable(name, value);
                    this.weft$removed(parts, i);
                }
                return;
            }
        }
    }
}
