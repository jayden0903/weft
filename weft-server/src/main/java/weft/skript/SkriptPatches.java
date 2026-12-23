package weft.skript;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import weft.Switch;
import weft.compat.ClassTemplate;

/**
 * Skript does the same work again for every player. These are the places where it does not have to.
 *
 * <p>The replacements are in {@code weft.skript.code}, one class per class of Skript; see {@link ClassTemplate}
 * for how they get in. {@code -Dweft.skript=false} leaves Skript as it is. Each item has a switch of its own, which
 * calls Skript's own method when it is off.</p>
 */
public final class SkriptPatches {

    /** Where the replacements are. */
    static final String CODE = "weft/skript/code/";

    /** For all of it. Without this no class of Skript changes. */
    public static final Switch ON = Switch.of("skript", true);

    /** The entity type that is closest to a class of entities. */
    public static final Switch MATCH = item("match");
    /** Texts, numbers and the like become bytes on the thread that saves them, which is woken once per run of changes. */
    public static final Switch SAVE = item("save");
    /** The last queued change of a variable by name, for reads while the file is rewritten. */
    public static final Switch QUEUE = item("queue");

    /** Answers that are always the same: the type that writes a class, triggers of an event, operators, comparators, converters. */
    public static final Switch CACHES = item("cache");
    /** Finished names of variables per place in a script, and where the tree has their values. */
    public static final Switch NAMES = item("names");

    private static final List<Switch> ITEMS = List.of(MATCH, SAVE, QUEUE, CACHES, NAMES);

    private SkriptPatches() {
    }

    private static Switch item(final String name) {
        // one item can be turned off, but nothing is on without the whole
        final Switch own = Switch.of("skript." + name, true);
        return ON.enabled() ? own : new Switch(own.name(), false, own.tested());
    }

    /** What the log says is on. */
    public static String items() {
        final StringBuilder out = new StringBuilder();
        for (final Switch item : ITEMS) {
            if (item.enabled()) {
                out.append(out.isEmpty() ? "" : ", ").append(item.name().substring("skript.".length()));
            }
        }
        return out.toString();
    }

    /** Class name to sum for every class of this version that is changed or relied on; null if the version is unknown. */
    public static Map<String, String> table(final String version) {
        final String table = Sums.table(version);
        if (table == null) {
            return null;
        }
        final Map<String, String> out = new LinkedHashMap<>();
        for (final String line : table.split("\n")) {
            final int space = line.indexOf(' ');
            out.put(line.substring(space + 1), line.substring(0, space));
        }
        return out;
    }

    /** Methods that the compiler named, and named differently in this version. */
    static Map<String, String> renamed(final String version, final String name) {
        if (version.startsWith("2.16.") && name.equals("ch/njol/skript/variables/Variables")) {
            return Map.of("lambda$static$5", "lambda$static$0");
        }
        return Map.of();
    }

    /** The changed ones among these classes, by path. */
    public static Map<String, byte[]> patch(final String version, final Map<String, byte[]> classes) throws IOException {
        Names.keepEmptyEnd = !version.startsWith("2.14.");
        final Map<String, byte[]> out = new HashMap<>();
        for (final String name : Sums.CHANGED) {
            final byte[] template;
            try (final InputStream in = SkriptPatches.class.getResourceAsStream('/' + CODE + name + ".class")) {
                template = in.readAllBytes();
            }
            out.put(name + ".class", ClassTemplate.apply(classes.get(name + ".class"), template, CODE, renamed(version, name)));
        }
        return out;
    }
}
