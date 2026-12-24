package weft.skript.compile;

import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Set;

/**
 * Which local variables are still asked for from a line on. The body of a loop can only be left out for one player if nobody
 * reads later what it would have left in them: neither the next player nor the lines after the loop.
 */
final class Live {

    private final Writer writer;
    private final Map<Object, Set<String>> before = new IdentityHashMap<>();
    /** Every name that the trigger names. */
    private final Set<String> all = new HashSet<>();

    Live(final Writer writer) {
        this.writer = writer;
        final Object[] items = writer.steps.keySet().toArray();
        for (final Object item : items) {
            for (final Object part : writer.parts(item)) {
                this.all.addAll(writer.elements.of(part).names.keySet());
            }
        }
        boolean changed = true;
        while (changed) {
            changed = false;
            for (int i = items.length - 1; i >= 0; --i) {
                changed |= this.look(items[i]);
            }
        }
    }

    private boolean look(final Object item) {
        final Writer.Step step = this.writer.steps.get(item);
        final Set<String> live = new HashSet<>();
        for (final Object next : new Object[]{step.then(), step.otherwise()}) {
            if (next != null) {
                live.addAll(this.before.getOrDefault(next, Set.of()));
            }
        }
        if (step.kind() == Writer.Kind.LEAVE || step.kind() == Writer.Kind.WALK) {
            // Skript goes on by itself
            live.addAll(this.all);
        }
        final String written = this.written(item);
        if (written != null) {
            live.remove(written);
            final Object changer = Tree.get(item, "changer");
            if (changer != null) {
                this.reads(changer, live);
            }
        } else {
            this.writer.parts(item).forEach(part -> this.reads(part, live));
        }
        final Set<String> known = this.before.computeIfAbsent(item, i -> new HashSet<>());
        return known.addAll(live);
    }

    private void reads(final Object part, final Set<String> to) {
        final Elements.Uses uses = this.writer.elements.of(part);
        if (uses.all || uses.firsts.containsKey(null)) {
            to.addAll(this.all);
        }
        to.addAll(uses.names.keySet());
        uses.firsts.keySet().stream().filter(java.util.Objects::nonNull).forEach(to::add);
    }

    /** The one local variable that this line gives a value of its own or takes its value from, null if it does something else. */
    private String written(final Object item) {
        if (!this.writer.simpleName(item).equals("EffChange")) {
            return null;
        }
        final String mode = Tree.get(item, "mode").toString();
        final Object changed = Tree.get(item, "changed");
        if (!mode.equals("SET") && !mode.equals("DELETE") || !this.writer.simpleName(changed).equals("Variable") || !Tree.is(changed, "local") || Tree.is(changed, "list")) {
            return null;
        }
        final Object text = Tree.get(changed, "name");
        if (!Tree.is(text, "isSimple")) {
            return null;
        }
        final String simple = (String) Tree.get(text, "simple");
        return this.writer.insensitive ? simple.toLowerCase(java.util.Locale.ENGLISH) : simple;
    }

    /** Whether nobody asks later for what a run of the body of this loop leaves in these local variables. */
    boolean isForgotten(final Object loop, final Set<String> written) {
        if (this.writer.elements.keepsSection && !written.isEmpty()) {
            // somebody may ask at any time
            return false;
        }
        return java.util.Collections.disjoint(this.before.get(loop), written);
    }
}
