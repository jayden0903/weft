import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

/**
 * Finds everything in the server that more than one thread could change: statics, fields of objects that exist once per process
 * (blocks, items), and fields of the objects of a level. Each find needs a class in rules.tsv, which explains the classes. A find without
 * one is printed, and the exit code is 1.
 *
 * <pre>java -cp asm.jar:asm-tree.jar StateScan.java server.jar rules.tsv state.tsv</pre>
 */
public class StateScan {

    private static final Pattern SCANNED = Pattern.compile("(net/minecraft|ca/spottedleaf/moonrise|io/papermc/paper|org/bukkit/craftbukkit|org/spigotmc|com/destroystokyo/paper|co/aikar|alternate/current|weft)/.*");
    /** Classes with one object per process. All their mutable fields are shared by all levels. */
    private static final List<String> SINGLETONS = List.of("net/minecraft/world/level/block/state/BlockBehaviour", "net/minecraft/world/item/Item", "net/minecraft/world/level/material/Fluid",
        "net/minecraft/world/entity/EntityType", "net/minecraft/world/effect/MobEffect", "net/minecraft/world/level/block/entity/BlockEntityType", "net/minecraft/world/item/enchantment/Enchantment",
        "net/minecraft/world/level/block/state/StateHolder", "net/minecraft/core/dispenser/DispenseItemBehavior", "net/minecraft/world/level/block/SoundType", "net/minecraft/world/item/crafting/Recipe",
        "net/minecraft/world/entity/ai/attributes/Attribute", "net/minecraft/world/entity/ai/memory/MemoryModuleType", "net/minecraft/world/entity/ai/sensing/SensorType", "net/minecraft/core/Holder", "net/minecraft/tags/TagKey");
    /** Packages in which the fields of all objects count, if no rule names a class above it. */
    private static final Pattern LEVEL = Pattern.compile("net/minecraft/(world/(level|scores|ticks|entity/(ai/village|raid)|RandomSequences?)|server/(level|bossevents|players|ServerScoreboard|MinecraftServer|ServerTickRateManager|ServerFunctionManager|network/ServerConnectionListener)).*"
        + "|ca/spottedleaf/moonrise/.*|alternate/current/.*|org/bukkit/craftbukkit/(CraftServer|CraftWorld|CraftWorldBorder|scoreboard|boss|scheduler).*|weft/.*|io/papermc/paper/(antixray|redstone|threadedregions|entity/activation|raytracing|world).*");
    private static final Set<String> CHANGERS = Set.of("add", "put", "remove", "clear", "addAll", "putAll", "removeAll", "retainAll", "removeIf", "set", "push", "poll", "pop", "addFirst", "addLast", "removeFirst", "removeLast", "pollFirst", "pollLast",
        "removeInt", "removeLong", "addTo", "computeIfAbsent", "computeIfPresent", "compute", "merge", "offer", "enqueue", "dequeue", "dequeueInt", "dequeueLong", "putIfAbsent", "replace", "replaceAll", "sort", "defaultReturnValue", "enqueueFirst", "getAndMoveToFirst",
        "getAndMoveToLast", "putAndMoveToFirst", "putAndMoveToLast", "removeLastLong", "removeFirstLong", "mergeInt", "setSize", "append", "setLength", "setSeed", "next", "nextInt", "nextDouble", "nextFloat", "nextBoolean", "nextGaussian", "nextLong", "range", "selector", "flip");
    private static final Pattern SAFE_TYPE = Pattern.compile("java/util/concurrent/.*|java/lang/ThreadLocal|java/lang/ThreadLocal<.*|java/util/concurrent/atomic/.*|java/lang/invoke/.*|.*/concurrentutil/.*Concurrent.*|.*/concurrentutil/(collection/MultiThreaded|lock/|executor/|numa|scheduler).*|org/slf4j/Logger|com/google/common/(cache/.*|util/concurrent/.*)");
    private static final Pattern FIXED_TYPE = Pattern.compile("java/lang/(String|Class|Integer|Long|Double|Float|Boolean|Byte|Short|Character|Object|Runnable|Iterable|Enum)|java/util/(regex/Pattern|UUID|Locale|Optional.*|function/.*|Comparator)|com/google/common/collect/Immutable.*|com/mojang/.*|java/(time|text|nio/file|math|net)/.*|net/kyori/.*|java/util/function/.*|com/google/gson/.*|io/netty/util/AttributeKey|joptsimple/.*");
    private static final Pattern COLLECTION = Pattern.compile("java/util/.*|it/unimi/dsi/fastutil/.*|com/google/common/collect/(?!Immutable).*|java/lang/StringBuilder|java/util/Random|ca/spottedleaf/(concurrentutil/(map/SWMR|collection|list)|moonrise/common/(list|map|set)).*");

    private static final Map<String, ClassNode> CLASSES = new TreeMap<>();
    /** The classes of the server that some static field has the type of: whoever changes such an object changes it for everybody. */
    private static final Set<String> HELD = new TreeSet<>();
    /** What they extend. */
    private static final Set<String> ABOVE_HELD = new TreeSet<>();
    /** Per field, the methods outside the class initialiser or constructor that write it, or that change the object in it. */
    private static final Map<String, Set<String>> WRITTEN = new TreeMap<>();
    private static final Map<String, Set<String>> CHANGED = new TreeMap<>();

    private static final String EVERY_FIELD = pattern("*").pattern();

    private record Rule(Pattern owner, String above, Pattern field, String kind, String reason, String text, int[] uses) {
        /** A static that nothing changes needs no rule, and one that is changed can not belong to an area or a turn unless the rule names it. */
        boolean matches(final Found entry) {
            final String owner = entry.owner;
            if (this.field.pattern().equals(EVERY_FIELD) && entry.what.startsWith("static") && (entry.writers.isEmpty() || this.kind.equals("area") || this.kind.equals("turn"))) {
                return false;
            }
            return this.field.matcher(entry.field).matches() && (this.above != null ? isA(owner, this.above) : this.owner.matcher(owner).matches());
        }
    }

    private record Found(String owner, String field, String type, String what, Set<String> writers) {
    }

    public static void main(final String[] args) throws Exception {
        read(Path.of(args[0]));
        CLASSES.values().forEach(StateScan::findWrites);
        for (final ClassNode node : CLASSES.values()) {
            for (final FieldNode field : node.fields) {
                final Type type = Type.getType(field.desc);
                final Type element = type.getSort() == Type.ARRAY ? type.getElementType() : type;
                final ClassNode held = (field.access & Opcodes.ACC_STATIC) == 0 || element.getSort() != Type.OBJECT ? null : CLASSES.get(element.getInternalName());
                if (held != null && (held.access & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ENUM)) == 0 && !isA(held.name, "net/minecraft/world/entity/Entity")) {
                    HELD.add(held.name);
                    for (ClassNode above = CLASSES.get(held.superName); above != null; above = CLASSES.get(above.superName)) {
                        ABOVE_HELD.add(above.name);
                    }
                }
            }
        }
        final List<Rule> rules = rules(Path.of(args[1]));
        final List<Found> found = new ArrayList<>();
        CLASSES.values().forEach(node -> find(node, found));
        final StringBuilder table = new StringBuilder("class\towner\tfield\ttype\twhat\treason\twritten by\n");
        final List<String> open = new ArrayList<>();
        final Map<String, Integer> count = new TreeMap<>();
        for (final Found entry : found) {
            String kind = null;
            String reason = null;
            for (final Rule rule : rules) {
                if (rule.matches(entry)) {
                    kind = rule.kind;
                    reason = rule.reason;
                    ++rule.uses[0];
                    break;
                }
            }
            if (kind == null && entry.what.startsWith("static")) {
                if (entry.writers.isEmpty()) {
                    kind = "fixed";
                    reason = "nothing in the server changes it after the class was initialised";
                } else if (SAFE_TYPE.matcher(entry.type).matches() && entry.what.equals("static final")) {
                    kind = "safe";
                    reason = "a type for several threads";
                }
            }
            if (kind == null) {
                kind = "OPEN";
                reason = "no rule";
                open.add(entry.owner + "\t" + entry.field + "\t" + entry.type + "\t" + entry.what + "\t" + some(entry.writers));
            }
            count.merge(kind, 1, Integer::sum);
            table.append(String.join("\t", kind, entry.owner, entry.field, entry.type, entry.what, reason, some(entry.writers))).append('\n');
        }
        Files.writeString(Path.of(args[2]), table);
        for (final Rule rule : rules) {
            if (rule.uses[0] == 0) {
                System.out.println("rule without a field: " + rule.text);
            }
        }
        System.out.println(CLASSES.size() + " classes, " + found.size() + " places: " + count);
        if (!open.isEmpty()) {
            System.out.println("Nobody has said what several threads may do with these. Add them to " + args[1] + ":");
            open.forEach(line -> System.out.println("  " + line));
            System.exit(1);
        }
    }

    private static String some(final Collection<String> writers) {
        return writers.stream().limit(6).reduce((a, b) -> a + ", " + b).orElse("-") + (writers.size() > 6 ? " and " + (writers.size() - 6) + " more" : "");
    }

    private static void read(final Path jar) throws IOException {
        try (JarFile file = new JarFile(jar.toFile())) {
            for (final var entries = file.entries(); entries.hasMoreElements();) {
                final var entry = entries.nextElement();
                if (entry.getName().endsWith(".class") && SCANNED.matcher(entry.getName()).matches()) {
                    final ClassNode node = new ClassNode();
                    new ClassReader(file.getInputStream(entry).readAllBytes()).accept(node, ClassReader.SKIP_FRAMES);
                    CLASSES.put(node.name, node);
                }
            }
        }
    }

    /** Lines of: class, owner, field, reason. An owner with + in front stands for its subclasses too, * for anything within a name. */
    private static List<Rule> rules(final Path path) throws IOException {
        final List<Rule> rules = new ArrayList<>();
        for (final String line : Files.readAllLines(path)) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            final String[] parts = line.split("\t+", 4);
            if (parts.length < 4) {
                throw new IllegalArgumentException("not four columns: " + line);
            }
            final boolean above = parts[1].startsWith("+");
            rules.add(new Rule(above ? null : pattern(parts[1]), above ? full(parts[1].substring(1)) : null, pattern(parts[2]), parts[0], parts[3], line, new int[1]));
        }
        return rules;
    }

    private static Pattern pattern(final String text) {
        final StringBuilder out = new StringBuilder(text.indexOf('/') < 0 ? "(?:.*/)?" : "");
        for (final char c : text.toCharArray()) {
            out.append(c == '*' ? ".*" : c == '|' ? "|" + (text.indexOf('/') < 0 ? "(?:.*/)?" : "") : Pattern.quote(String.valueOf(c)));
        }
        return Pattern.compile(out.toString());
    }

    private static String full(final String name) {
        return CLASSES.keySet().stream().filter(key -> key.equals(name) || key.endsWith("/" + name)).findFirst().orElseThrow(() -> new IllegalArgumentException("no class " + name));
    }

    private static boolean isA(final String name, final String above) {
        for (String at = name; at != null;) {
            if (at.equals(above)) {
                return true;
            }
            final ClassNode node = CLASSES.get(at);
            if (node == null) {
                return false;
            }
            for (final String type : node.interfaces) {
                if (isA(type, above)) {
                    return true;
                }
            }
            at = node.superName;
        }
        return false;
    }

    private static void findWrites(final ClassNode node) {
        for (final MethodNode method : node.methods) {
            Frame<SourceValue>[] frames = null;
            for (final AbstractInsnNode instruction : method.instructions) {
                if (instruction instanceof final FieldInsnNode field && (field.getOpcode() == Opcodes.PUTSTATIC || field.getOpcode() == Opcodes.PUTFIELD)) {
                    if (!startsUp(node, method, field)) {
                        WRITTEN.computeIfAbsent(key(field.owner, field.name), key -> new TreeSet<>()).add(at(node, method));
                    }
                    continue;
                }
                final int depth;
                if (instruction instanceof final MethodInsnNode call && call.getOpcode() != Opcodes.INVOKESTATIC && CHANGERS.contains(call.name)) {
                    depth = Type.getArgumentTypes(call.desc).length;
                } else if (instruction.getOpcode() >= Opcodes.IASTORE && instruction.getOpcode() <= Opcodes.SASTORE) {
                    depth = 2;
                } else {
                    continue;
                }
                if (frames == null) {
                    try {
                        frames = new Analyzer<>(new SourceInterpreter()).analyze(node.name, method);
                    } catch (final Exception e) {
                        break;
                    }
                }
                final Frame<SourceValue> frame = frames[method.instructions.indexOf(instruction)];
                if (frame != null) {
                    changes(node, method, frames, frame.getStack(frame.getStackSize() - 1 - depth), 0);
                }
            }
        }
    }

    private static void changes(final ClassNode node, final MethodNode method, final Frame<SourceValue>[] frames, final SourceValue value, final int depth) {
        for (final AbstractInsnNode source : value.insns) {
            if (source instanceof final FieldInsnNode field) {
                if (!startsUp(node, method, field)) {
                    CHANGED.computeIfAbsent(key(field.owner, field.name), key -> new TreeSet<>()).add(at(node, method));
                }
            } else if (depth < 5 && frames[method.instructions.indexOf(source)] != null) {
                final Frame<SourceValue> frame = frames[method.instructions.indexOf(source)];
                switch (source.getOpcode()) {
                    case Opcodes.ALOAD -> changes(node, method, frames, frame.getLocal(((org.objectweb.asm.tree.VarInsnNode)source).var), depth + 1);
                    case Opcodes.CHECKCAST, Opcodes.ASTORE, Opcodes.DUP -> changes(node, method, frames, frame.getStack(frame.getStackSize() - 1), depth + 1);
                    case Opcodes.AALOAD -> changes(node, method, frames, frame.getStack(frame.getStackSize() - 2), depth + 1);
                    default -> { }
                }
            }
        }
    }

    /** The first value of a field is no change of it. */
    private static boolean startsUp(final ClassNode node, final MethodNode method, final FieldInsnNode field) {
        final boolean ofStatic = field.getOpcode() == Opcodes.PUTSTATIC || field.getOpcode() == Opcodes.GETSTATIC;
        return ofStatic ? method.name.equals("<clinit>") : method.name.equals("<init>") && isA(node.name, field.owner);
    }

    private static String at(final ClassNode node, final MethodNode method) {
        return node.name.substring(node.name.lastIndexOf('/') + 1) + "." + method.name;
    }

    /** By the class that declares it. */
    private static String key(final String owner, final String name) {
        for (String at = owner; at != null && CLASSES.get(at) != null; at = CLASSES.get(at).superName) {
            for (final FieldNode field : CLASSES.get(at).fields) {
                if (field.name.equals(name)) {
                    return at + "." + name;
                }
            }
        }
        return owner + "." + name;
    }

    private static void find(final ClassNode node, final List<Found> found) {
        final boolean once = SINGLETONS.stream().anyMatch(type -> isA(node.name, type))
            || HELD.stream().anyMatch(type -> isA(node.name, type)) || ABOVE_HELD.contains(node.name);
        final boolean ofLevel = LEVEL.matcher(node.name).matches();
        for (final FieldNode field : node.fields) {
            final boolean isStatic = (field.access & Opcodes.ACC_STATIC) != 0;
            if (!isStatic && !once && !ofLevel || (field.access & Opcodes.ACC_SYNTHETIC) != 0) {
                continue;
            }
            final boolean isFinal = (field.access & Opcodes.ACC_FINAL) != 0;
            final Set<String> writers = new TreeSet<>(WRITTEN.getOrDefault(node.name + "." + field.name, Set.of()));
            final Type type = Type.getType(field.desc);
            final String name = type.getSort() == Type.OBJECT ? type.getInternalName() : type.getClassName();
            final boolean changeable = type.getSort() == Type.ARRAY || type.getSort() == Type.OBJECT && !FIXED_TYPE.matcher(name).matches();
            if (changeable) {
                writers.addAll(CHANGED.getOrDefault(node.name + "." + field.name, Set.of()));
            }
            final boolean collection = type.getSort() == Type.ARRAY || type.getSort() == Type.OBJECT && COLLECTION.matcher(name).matches();
            if (isStatic ? isFinal && !changeable : isFinal && (!changeable || writers.isEmpty() && !collection) || !isFinal && writers.isEmpty()) {
                continue; // it cannot change
            }
            if (!isStatic && isFinal && writers.isEmpty()) {
                continue; // a collection that nobody fills after the constructor
            }
            found.add(new Found(node.name, field.name, name, (isStatic ? "static" : once ? "once" : "level") + (isFinal ? " final" : ""), writers));
        }
    }
}
