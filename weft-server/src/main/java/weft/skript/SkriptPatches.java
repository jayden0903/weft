package weft.skript;

import java.io.IOException;
import java.io.InputStream;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import weft.Switch;
import weft.compat.ClassTemplate;
import weft.skript.compile.Known;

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
    /** A change that Skript writes into a file that is closed already is only counted, see {@link weft.skript.code.ch.njol.skript.variables.FlatFileStorage}. */
    public static final Switch CLOSED = item("closed");
    /** The last queued change of a variable by name, for reads while the file is rewritten. */
    public static final Switch QUEUE = item("queue");

    /** Answers that are always the same: the type that writes a class, triggers of an event, operators, comparators, converters. */
    public static final Switch CACHES = item("cache");
    /** Finished names of variables per place in a script, and where the tree has their values. */
    public static final Switch NAMES = item("names");

    /** The aliases are loaded without the faults of two threads at the start, see {@link AliasLoad}. No speed, a repair, and only for 2.14.3: later releases load them on the server thread. */
    public static final Switch START = item("start");

    /** Global variables that were found before are read without a lock. */
    public static final Switch READS = item("reads");
    /** Giving a variable the value that it has already does nothing. */
    public static final Switch SAME = item("same");

    /** Triggers that run often become Java code, see {@link weft.skript.compile.Compiler}. Only for one version, and needs the names. */
    public static final Switch COMPILED = codeSwitch();

    /** Colours and formats, numbers in texts and the text of a display without patterns, streams and JSON. */
    public static final Switch TEXT = item("text");
    /** The name and the lore of an item without a copy of its meta. */
    public static final Switch ITEMS_READ = item("items");
    /** A text for several players is made once and sent once. */
    public static final Switch SEND = item("send");
    /** Triggers and loops over players are left out while they would do nothing, see {@link weft.skript.compile.Still}. */
    public static final Switch STILL = partOfCode("still");
    /** Fewer questions for that: the joined one only before a trigger that it could leave out, and a trigger that has nothing to do either joins it. */
    public static final Switch STILL_JOIN = partOfCode("still.join");
    /** What a script asks of a block is only worked out once for every kind of block, see {@link weft.skript.compile.BlockTest}. */
    public static final Switch BLOCKS = partOfCode("blocks");
    /** Loops over the players around a place only ask the server for players, and all players are only listed again when somebody has come or gone. */
    public static final Switch NEAR = item("near");
    /** What a script asks of the items of a player is only worked out again when they have changed, see {@link weft.skript.compile.ItemTest}. */
    public static final Switch ITEMS_KEPT = partOfCode("itemtests");
    /** A line of a scoreboard that has the same text already is left alone, see {@link weft.skript.compile.Sidebar}. */
    public static final Switch SIDEBAR = partOfCode("sidebar");
    /** The triggers of an event are gone through without an object for each. */
    public static final Switch DISPATCH = item("dispatch");
    /** What functions gave for the same arguments, see {@link weft.skript.compile.Answers}. A part of {@link #COMPILED}. */
    public static final Switch ANSWERS = item("answers");

    /** More parts of scripts that are code themselves, see {@link weft.skript.compile.Values}. A part of {@link #COMPILED}, looked at when the code is made. */
    public static final Switch MORE = item("parts");

    private static final List<Switch> ITEMS = List.of(START, MATCH, SAVE, CLOSED, QUEUE, CACHES, NAMES, READS, SAME, NEAR, DISPATCH, TEXT, ITEMS_READ, SEND, COMPILED, STILL, STILL_JOIN, BLOCKS, ITEMS_KEPT, SIDEBAR, ANSWERS, MORE);
    /** Those of them that only do something in the version {@link #COMPILED} is for. */
    private static final Set<Switch> FOR_ONE_VERSION = Set.of(START, TEXT, ITEMS_READ, SEND, COMPILED, STILL, STILL_JOIN, BLOCKS, ITEMS_KEPT, SIDEBAR, ANSWERS, MORE);

    /** These change for {@link #COMPILED} alone, so only in the version it is for. */
    static final Set<String> FOR_CODE = Set.of("ch/njol/skript/lang/Trigger", "ch/njol/skript/lang/LoopSection", "ch/njol/skript/sections/SecLoop",
        "ch/njol/skript/expressions/base/EventValueExpression", "ch/njol/skript/expressions/arithmetic/ArithmeticChain", "org/skriptlang/skript/common/function/FunctionReference");

    /** These change for {@link #TEXT}, {@link #ITEMS_READ} and {@link #SEND} alone, and only in the version they were written against. */
    private static final Set<String> FOR_EFFECTS = Set.of("ch/njol/skript/aliases/ItemType", "ch/njol/skript/classes/data/JavaClasses$NumberParser", "ch/njol/skript/effects/EffActionBar",
        "ch/njol/skript/effects/EffBroadcast", "ch/njol/skript/effects/EffMessage", "ch/njol/skript/effects/EffSendTitle", "ch/njol/skript/expressions/ExprLore",
        "ch/njol/skript/util/chat/ChatMessages", "ch/njol/util/StringUtils", "org/skriptlang/skript/bukkit/base/types/SlotClassInfo$SlotNameHandler",
        "org/skriptlang/skript/bukkit/misc/expressions/ExprTextOf", "org/skriptlang/skript/common/properties/conditions/PropCondContains");

    /** These change for {@link #START} alone, and only in the version that loads the aliases beside the server thread at the start. */
    private static final Set<String> FOR_START = Set.of("ch/njol/skript/aliases/Aliases", "ch/njol/skript/entity/EntityData$EntityDataInfo", "ch/njol/skript/localization/Noun");

    private SkriptPatches() {
    }

    /** Whether this class stays as it is in this version. */
    static boolean leavesOut(final String version, final String name) {
        return !compiles(version) && (FOR_CODE.contains(name) || FOR_EFFECTS.contains(name) || FOR_START.contains(name));
    }

    private static Switch item(final String name) {
        // one item can be turned off, but nothing is on without the whole
        final Switch own = Switch.of("skript." + name, true);
        return ON.enabled() ? own : new Switch(own.name(), false, own.tested());
    }

    private static Switch codeSwitch() {
        final Switch own = item("code");
        return NAMES.enabled() && CACHES.enabled() && QUEUE.enabled() ? own : new Switch(own.name(), false, own.tested());
    }

    private static Switch partOfCode(final String name) {
        final Switch own = item(name);
        return COMPILED.enabled() ? own : new Switch(own.name(), false, own.tested());
    }

    /** Whether triggers can become code in this version. */
    static boolean compiles(final String version) {
        return version.equals(Known.VERSION);
    }

    /** What the log says is on. */
    public static String items(final String version) {
        final StringBuilder out = new StringBuilder();
        for (final Switch item : ITEMS) {
            if (item.enabled() && (compiles(version) || !FOR_ONE_VERSION.contains(item))) {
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
            if (leavesOut(version, name) || FOR_CODE.contains(name) && !COMPILED.enabled() || FOR_START.contains(name) && !START.enabled()) {
                continue;
            }
            final byte[] template;
            try (final InputStream in = SkriptPatches.class.getResourceAsStream('/' + CODE + name + ".class")) {
                template = in.readAllBytes();
            }
            out.put(name + ".class", ClassTemplate.apply(classes.get(name + ".class"), template, CODE, renamed(version, name)));
        }
        return out;
    }
}
