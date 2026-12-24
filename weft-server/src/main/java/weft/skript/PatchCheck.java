package weft.skript;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import weft.compat.ClassSum;
import weft.compat.ClassTemplate;
import weft.skript.compile.Known;

/**
 * For whoever writes the replacements, never used by the server. Makes {@code Sums.java} out of the replacements and
 * the jars of Skript, then checks that every name they use is there in Skript, and lets the JVM verify the changed classes.
 *
 * <p>{@code java -cp <server jar>:<libraries> weft.skript.PatchCheck <Sums.java> <version> <Skript.jar> ...}</p>
 */
public final class PatchCheck {

    private PatchCheck() {
    }

    public static void main(final String[] args) throws Exception {
        final Path self = Path.of(PatchCheck.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        final Map<String, byte[]> templates = new TreeMap<>();
        final TreeSet<String> changed = new TreeSet<>();
        try (JarFile server = new JarFile(self.toFile())) {
            for (final JarEntry entry : server.stream().toList()) {
                final String name = entry.getName();
                if (name.startsWith(SkriptPatches.CODE) && name.endsWith(".class") && name.indexOf('/', SkriptPatches.CODE.length()) > 0) {
                    final byte[] bytes = server.getInputStream(entry).readAllBytes();
                    templates.put(name.substring(SkriptPatches.CODE.length(), name.length() - 6), bytes);
                    final String text = new String(bytes, StandardCharsets.ISO_8859_1);
                    if (text.contains("ClassTemplate$Replace;") || text.contains("ClassTemplate$Add;")) {
                        changed.add(name.substring(SkriptPatches.CODE.length(), name.length() - 6));
                    }
                }
            }
        }
        final StringBuilder out = new StringBuilder("package weft.skript;\n\n/** Made by {@link PatchCheck} from the releases of Skript. See {@link weft.compat.ClassSum}. */\npublic final class Sums {\n\n"
            + "    /** The changed classes. */\n    public static final String[] CHANGED = {\n");
        changed.forEach(name -> out.append("        \"").append(name).append("\",\n"));
        out.append("    };\n\n    private Sums() {\n    }\n\n    /** Every class that is changed or relied on, null for a version nobody has looked at. */\n"
            + "    public static String table(final String version) {\n        return switch (version) {\n");
        int problems = 0;
        for (int i = 1; i < args.length; i += 2) {
            try (JarFile skript = new JarFile(args[i + 1])) {
                out.append("            case \"").append(args[i]).append("\" -> \"\"\"\n");
                final boolean compiles = SkriptPatches.compiles(args[i]);
                final TreeSet<String> relied = needed(templates, changed, args[i]);
                if (compiles) {
                    relied.addAll(Known.paths());
                }
                for (final String name : relied) {
                    final JarEntry entry = skript.getJarEntry(name + ".class");
                    if (entry == null) {
                        throw new IllegalStateException("not in Skript " + args[i] + ": " + name);
                    }
                    out.append("                ").append(ClassSum.of(skript.getInputStream(entry).readAllBytes())).append(' ').append(name).append('\n');
                }
                out.append("                \"\"\";\n");
                final Map<String, byte[]> patched = new HashMap<>();
                for (final String name : changed) {
                    if (SkriptPatches.leavesOut(args[i], name)) {
                        continue;
                    }
                    patched.put(name, ClassTemplate.apply(skript.getInputStream(skript.getJarEntry(name + ".class")).readAllBytes(), templates.get(name), SkriptPatches.CODE, SkriptPatches.renamed(args[i], name)));
                }
                final int here = names(skript, relied, templates, patched, SkriptPatches.CODE) + verify(skript, patched);
                System.out.println("Skript " + args[i] + ": " + relied.size() + " classes relied on, " + patched.size() + " changed, " + here + " problems");
                problems += here;
            }
        }
        out.append("            default -> null;\n        };\n    }\n}\n");
        Files.writeString(Path.of(args[0]), out);
        System.exit(problems == 0 ? 0 : 1);
    }

    /** The changed classes and all stand-ins that they name, directly or not. */
    private static TreeSet<String> needed(final Map<String, byte[]> templates, final Set<String> changed, final String version) {
        final TreeSet<String> found = new TreeSet<>();
        final List<String> todo = new ArrayList<>(changed);
        todo.removeIf(name -> SkriptPatches.leavesOut(version, name));
        while (!todo.isEmpty()) {
            final String name = todo.removeLast();
            if (templates.containsKey(name) && found.add(name)) {
                new ClassReader(templates.get(name)).accept(new ClassRemapper(new ClassNode(), new Remapper() {
                    @Override
                    public String map(final String other) {
                        if (other.startsWith(SkriptPatches.CODE)) {
                            todo.add(other.substring(SkriptPatches.CODE.length()));
                        }
                        return other;
                    }
                }), 0);
            }
        }
        return found;
    }

    private static ClassNode read(final JarFile jar, final Map<String, byte[]> patched, final Map<String, ClassNode> read, final String name) throws IOException {
        ClassNode node = read.get(name);
        if (node == null) {
            byte[] bytes = patched.get(name);
            if (bytes == null) {
                final JarEntry entry = jar.getJarEntry(name + ".class");
                if (entry == null) {
                    return null;
                }
                bytes = jar.getInputStream(entry).readAllBytes();
            }
            node = new ClassNode();
            new ClassReader(bytes).accept(node, ClassReader.SKIP_FRAMES);
            read.put(name, node);
        }
        return node;
    }

    private static int names(final JarFile jar, final Set<String> relied, final Map<String, byte[]> templates, final Map<String, byte[]> patched, final String prefix) throws IOException {
        final Map<String, ClassNode> read = new HashMap<>();
        final List<String> problems = new ArrayList<>();
        for (final String name : patched.keySet()) {
            final ClassNode node = read(jar, patched, read, name);
            for (final MethodNode method : node.methods) {
                if ((method.access & Opcodes.ACC_NATIVE) != 0) {
                    problems.add(name + '.' + method.name + " is native");
                }
                for (AbstractInsnNode i = method.instructions.getFirst(); i != null; i = i.getNext()) {
                    if (i instanceof final MethodInsnNode call) {
                        check(jar, patched, read, problems, name + '.' + method.name, call.owner, call.name, call.desc, call.getOpcode() == Opcodes.INVOKESTATIC, call.itf, true);
                    } else if (i instanceof final FieldInsnNode field) {
                        check(jar, patched, read, problems, name + '.' + method.name, field.owner, field.name, field.desc, field.getOpcode() == Opcodes.GETSTATIC || field.getOpcode() == Opcodes.PUTSTATIC, false, false);
                    } else if (i instanceof final InvokeDynamicInsnNode dynamic) {
                        for (final Object argument : dynamic.bsmArgs) {
                            if (argument instanceof final Handle handle) {
                                check(jar, patched, read, problems, name + '.' + method.name, handle.getOwner(), handle.getName(), handle.getDesc(), handle.getTag() == Opcodes.H_INVOKESTATIC, handle.isInterface(), true);
                            }
                        }
                    }
                }
            }
        }
        // what the stand-ins say must be true as a whole: kind, parent class
        for (final Map.Entry<String, byte[]> template : templates.entrySet()) {
            if (!relied.contains(template.getKey())) {
                continue;
            }
            final ClassNode mine = new ClassNode();
            new ClassReader(template.getValue()).accept(new ClassRemapper(mine, new Remapper() {
                @Override
                public String map(final String name) {
                    return name.startsWith(prefix) ? name.substring(prefix.length()) : name;
                }
            }), ClassReader.SKIP_CODE);
            final ClassNode theirs = read(jar, patched, read, template.getKey());
            if ((mine.access & Opcodes.ACC_INTERFACE) != (theirs.access & Opcodes.ACC_INTERFACE)) {
                problems.add(template.getKey() + ": class or interface");
            }
            if (!mine.superName.equals("java/lang/Object") && !mine.superName.equals(theirs.superName)) {
                problems.add(template.getKey() + ": parent is " + theirs.superName);
            }
            for (final String parent : mine.interfaces) {
                if (!theirs.interfaces.contains(parent)) {
                    problems.add(template.getKey() + ": is no " + parent);
                }
            }
        }
        problems.forEach(System.out::println);
        return problems.size();
    }

    private static void check(final JarFile jar, final Map<String, byte[]> patched, final Map<String, ClassNode> read, final List<String> problems, final String where,
                              final String owner, final String name, final String descriptor, final boolean isStatic, final boolean isInterface, final boolean isMethod) throws IOException {
        if (owner.startsWith("[")) {
            return;
        }
        final ClassNode first = read(jar, patched, read, owner);
        if (first == null) {
            if (owner.startsWith("ch/njol/") || owner.startsWith("org/skriptlang/") || owner.startsWith("weft/skript/v")) {
                problems.add(where + ": no class " + owner);
            }
            return;
        }
        if (isMethod && isInterface != ((first.access & Opcodes.ACC_INTERFACE) != 0)) {
            problems.add(where + ": " + owner + " class or interface");
        }
        final List<String> todo = new ArrayList<>(List.of(owner));
        for (int i = 0; i < todo.size(); ++i) {
            final ClassNode node = read(jar, patched, read, todo.get(i));
            if (node == null) {
                // goes on outside of Skript; the JVM has the last word
                if (!todo.get(i).equals("java/lang/Object")) {
                    return;
                }
                if (isMethod && (name.equals("getClass") || name.equals("equals") || name.equals("hashCode") || name.equals("toString") || name.equals("<init>"))) {
                    return;
                }
                continue;
            }
            if (isMethod) {
                for (final MethodNode method : node.methods) {
                    if (method.name.equals(name) && method.desc.equals(descriptor)) {
                        access(problems, where, node.name, name, method.access);
                        if (((method.access & Opcodes.ACC_STATIC) != 0) != isStatic) {
                            problems.add(where + ": static or not, " + owner + '.' + name);
                        }
                        return;
                    }
                }
            } else {
                for (final FieldNode field : node.fields) {
                    if (field.name.equals(name) && field.desc.equals(descriptor)) {
                        access(problems, where, node.name, name, field.access);
                        if (((field.access & Opcodes.ACC_STATIC) != 0) != isStatic) {
                            problems.add(where + ": static or not, " + owner + '.' + name);
                        }
                        return;
                    }
                }
            }
            if (node.superName != null) {
                todo.add(node.superName);
            }
            todo.addAll(node.interfaces);
        }
        problems.add(where + ": no member " + owner + '.' + name + ' ' + descriptor);
    }

    private static void access(final List<String> problems, final String where, final String owner, final String name, final int access) {
        final String from = where.substring(0, where.indexOf('.'));
        final String nest = from.contains("$") ? from.substring(0, from.indexOf('$')) : from;
        final boolean same = owner.equals(nest) || owner.startsWith(nest + '$');
        final boolean samePackage = owner.substring(0, owner.lastIndexOf('/')).equals(from.substring(0, from.lastIndexOf('/')));
        if (!same && ((access & Opcodes.ACC_PRIVATE) != 0 || (access & Opcodes.ACC_PUBLIC) == 0 && !samePackage && where.contains("weft$"))) {
            problems.add(where + ": may not use " + owner + '.' + name);
        }
    }

    private static int verify(final JarFile jar, final Map<String, byte[]> patched) {
        int problems = 0;
        final ClassLoader loader = new ClassLoader(PatchCheck.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(final String name) throws ClassNotFoundException {
                final String path = name.replace('.', '/');
                byte[] bytes = patched.get(path);
                if (bytes == null) {
                    final JarEntry entry = jar.getJarEntry(path + ".class");
                    if (entry == null) {
                        throw new ClassNotFoundException(name);
                    }
                    try {
                        bytes = jar.getInputStream(entry).readAllBytes();
                    } catch (final IOException e) {
                        throw new ClassNotFoundException(name, e);
                    }
                }
                return this.defineClass(name, bytes, 0, bytes.length);
            }
        };
        for (final String name : patched.keySet()) {
            try {
                // asking for the methods links the class, and linking verifies it
                Class.forName(name.replace('/', '.'), false, loader).getDeclaredMethods();
            } catch (final ReflectiveOperationException | LinkageError e) {
                System.out.println(name + ": " + e);
                ++problems;
            }
        }
        return problems;
    }
}
