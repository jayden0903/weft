package weft.skript.compile;

import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** What the parts of a trigger have to do with its local variables and its loops. */
final class Elements {

    /** Parts of Skript that ask for local variables, or change them, without an expression for it. */
    private static final Set<String> BY_THEMSELVES = Set.of(
        "ch.njol.skript.effects.EffCopy", "ch.njol.skript.effects.EffTransform", "ch.njol.skript.effects.EffTeleport", "ch.njol.skript.effects.Delay",
        "ch.njol.skript.effects.IndeterminateDelay", "ch.njol.skript.lang.EffectSectionEffect", "ch.njol.skript.lang.ExpressionSection");
    /** Not looked into: these belong to the script or to Skript, not to the line. */
    private static final Set<String> NOT_OF_THE_LINE = Set.of(
        "org.skriptlang.skript.lang.script.Script", "ch.njol.skript.classes.ClassInfo", "ch.njol.skript.aliases.ItemType", "ch.njol.skript.aliases.ItemData",
        "ch.njol.skript.lang.function.Signature", "ch.njol.skript.util.Timespan", "ch.njol.skript.util.Date");

    /** What is known of one part and all below it. */
    static final class Uses {
        /** Every name of a local variable that is known as a whole; true if it is read or written as a list. */
        final Map<String, Boolean> names = new LinkedHashMap<>();
        /** First parts of names that are made while the script runs. */
        final Map<String, Boolean> firsts = new LinkedHashMap<>();
        /** Any local variable may be read or written. */
        boolean all;
        /** Loops whose next value is asked for in advance. */
        final Set<Object> peeked = Collections.newSetFromMap(new IdentityHashMap<>());
    }

    /** A section stands in the place of a value. That value keeps the event, and any line that gets hold of it can run the section. */
    boolean keepsSection;

    private final ClassLoader skript;
    private final boolean insensitive;
    private final Map<Object, Uses> known = new IdentityHashMap<>();

    Elements(final ClassLoader skript, final boolean insensitive) {
        this.skript = skript;
        this.insensitive = insensitive;
    }

    Uses of(final Object element) {
        Uses uses = this.known.get(element);
        if (uses == null) {
            uses = new Uses();
            this.look(element, uses, Collections.newSetFromMap(new IdentityHashMap<>()), true);
            this.known.put(element, uses);
        }
        return uses;
    }

    private void look(final Object at, final Uses uses, final Set<Object> seen, final boolean first) {
        if (at == null || !seen.add(at)) {
            return;
        }
        final Class<?> type = at.getClass();
        if (type.isArray() || type.getClassLoader() == null) {
            if (at instanceof Object[] || at instanceof java.util.Collection || at instanceof Map) {
                Tree.children(at, child -> this.look(child, uses, seen, false));
            }
            return;
        }
        if (type.getClassLoader() != this.skript) {
            if (type.getClassLoader() == Elements.class.getClassLoader() || type.isHidden()) {
                return;
            }
            // an addon can do anything
            uses.all |= !Addons.asksOnlyItsParts(type);
            if (!Tree.implementsInterface(type, "ch.njol.skript.lang.SyntaxElement")) {
                // the plugin itself, its players and all it knows: too much, and in use by the server thread
                return;
            }
        }
        final String name = type.getName();
        if (at instanceof Enum || type.isHidden() || NOT_OF_THE_LINE.contains(name) || name.startsWith("ch.njol.skript.config.")
            || Tree.extendsClass(type, "ch.njol.skript.entity.EntityData") || Tree.extendsClass(type, "ch.njol.skript.lang.function.Function")
            || !first && Tree.extendsClass(type, "ch.njol.skript.lang.TriggerSection")) {
            return;
        }
        if (BY_THEMSELVES.contains(name) || name.contains(".sections.") || name.contains("ExprSec") || Tree.extendsClass(type, "ch.njol.skript.util.AsyncEffect")) {
            uses.all = true;
        }
        if (Tree.extendsClass(type, "ch.njol.skript.expressions.base.SectionExpression")) {
            uses.all = true;
            this.keepsSection = true;
        }
        if (name.equals("ch.njol.skript.lang.Variable")) {
            if (Tree.is(at, "local")) {
                this.name(Tree.get(at, "name"), Tree.is(at, "list"), uses);
            }
            this.look(Tree.get(at, "name"), uses, seen, false);
            return;
        }
        if (name.equals("ch.njol.skript.expressions.ExprLoopValue")) {
            if (Tree.get(at, "selectedState").toString().equals("NEXT")) {
                uses.peeked.add(Tree.get(at, "loop"));
            }
            return;
        }
        Tree.children(at, child -> this.look(child, uses, seen, false));
    }

    private void name(final Object text, final boolean list, final Uses uses) {
        final String start;
        final boolean whole;
        if (Tree.is(text, "isSimple")) {
            start = (String) Tree.get(text, "simple");
            whole = true;
        } else {
            final Object part = ((Object[]) Tree.get(text, "strings"))[0];
            start = part instanceof final String string ? string : "";
            whole = false;
        }
        final String low = this.insensitive ? start.toLowerCase(java.util.Locale.ENGLISH) : start;
        final int end = low.indexOf("::");
        if (whole && end < 0 && !low.endsWith("*") && !low.isEmpty()) {
            uses.names.put(low, list);
        } else {
            // null: could be any name
            uses.firsts.put(end < 0 ? null : low.substring(0, end), true);
        }
    }
}
