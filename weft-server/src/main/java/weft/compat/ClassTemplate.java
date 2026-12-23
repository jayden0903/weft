package weft.compat;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.commons.ClassRemapper;
import org.objectweb.asm.commons.Remapper;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.MethodNode;

/**
 * Puts methods of a template into a class of a plugin.
 *
 * <p>The server cannot name the classes of a plugin. So the methods are written against stand-ins that have the same
 * names below a package of ours: {@code weft.skript.code.ch.njol.X} stands for {@code ch.njol.X}. A stand-in is never
 * loaded; only its class file is read, and the package is cut off from every name in it. Members without annotation say
 * what the class of the plugin has already.</p>
 */
public final class ClassTemplate {

    /** Takes the place of the plugin's method, which stays callable under its name with "weft$" in front. */
    @Retention(RetentionPolicy.CLASS)
    @Target(ElementType.METHOD)
    public @interface Replace {
    }

    /** Is added to the class of the plugin. */
    @Retention(RetentionPolicy.CLASS)
    @Target({ElementType.METHOD, ElementType.FIELD})
    public @interface Add {
    }

    private static final String REPLACE = Type.getDescriptor(Replace.class);
    private static final String ADD = Type.getDescriptor(Add.class);
    public static final String PREFIX = "weft$";
    private static final String LAMBDA = "weft$$";

    private ClassTemplate() {
    }

    /**
     * @param prefix  the package of the stand-ins, with slashes and one at the end
     * @param renamed methods of this class that have another name in this version of the plugin, by the name in the template
     * @return the class file of the plugin with the methods of the template
     */
    public static byte[] apply(final byte[] pluginClass, final byte[] template, final String prefix, final Map<String, String> renamed) {
        final ClassNode from = new ClassNode();
        final ClassReader reader = new ClassReader(template);
        final String self = reader.getClassName();
        final Set<String> lambdas = new HashSet<>();
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            @Override
            public MethodVisitor visitMethod(final int access, final String name, final String descriptor, final String signature, final String[] exceptions) {
                if ((access & Opcodes.ACC_SYNTHETIC) != 0 && name.startsWith("lambda$")) {
                    lambdas.add(name);
                }
                return null;
            }
        }, ClassReader.SKIP_CODE);
        reader.accept(new ClassRemapper(from, new Remapper() {
            @Override
            public String map(final String name) {
                return name.startsWith(prefix) ? name.substring(prefix.length()) : name;
            }

            @Override
            public String mapMethodName(final String owner, final String name, final String descriptor) {
                if (!owner.equals(self)) {
                    return name;
                }
                if (lambdas.contains(name)) {
                    return LAMBDA + name;
                }
                final boolean original = name.startsWith(PREFIX);
                final String other = renamed.get(original ? name.substring(PREFIX.length()) : name);
                return other == null ? name : original ? PREFIX + other : other;
            }
        }), ClassReader.SKIP_DEBUG);

        final ClassNode to = new ClassNode();
        new ClassReader(pluginClass).accept(to, 0);
        if (!to.name.equals(from.name)) {
            throw new IllegalStateException(from.name + " is not " + to.name);
        }

        final Set<String> addedFields = new HashSet<>();
        for (final FieldNode field : from.fields) {
            if (has(field.invisibleAnnotations, ADD)) {
                field.invisibleAnnotations = null;
                field.access |= Opcodes.ACC_SYNTHETIC;
                to.fields.add(field);
                addedFields.add(field.name);
            }
        }
        for (final MethodNode method : from.methods) {
            final boolean replaces = has(method.invisibleAnnotations, REPLACE);
            if (replaces) {
                final MethodNode original = find(to, method.name, method.desc);
                if (original == null) {
                    throw new IllegalStateException("no method " + to.name + '.' + method.name + method.desc);
                }
                method.access = original.access;
                method.signature = original.signature;
                method.exceptions = original.exceptions;
                method.visibleAnnotations = original.visibleAnnotations;
                method.visibleParameterAnnotations = original.visibleParameterAnnotations;
                method.invisibleAnnotations = null;
                method.invisibleParameterAnnotations = null;
                original.name = PREFIX + original.name;
                original.visibleAnnotations = null;
                // not visible to subclasses, or one that overrides the method would be found under this name as well
                original.access = original.access & ~(Opcodes.ACC_PUBLIC | Opcodes.ACC_PROTECTED) | Opcodes.ACC_PRIVATE | Opcodes.ACC_SYNTHETIC;
                to.methods.add(method);
            } else if (has(method.invisibleAnnotations, ADD) || method.name.startsWith(LAMBDA)) {
                if (find(to, method.name, method.desc) != null) {
                    throw new IllegalStateException("already there: " + to.name + '.' + method.name + method.desc);
                }
                method.invisibleAnnotations = null;
                method.access |= Opcodes.ACC_SYNTHETIC;
                to.methods.add(method);
            } else if (method.name.equals("<clinit>")) {
                initialise(to, method, addedFields);
            }
        }
        final ClassWriter writer = new ClassWriter(0);
        to.accept(writer);
        return writer.toByteArray();
    }

    /** The values of the added static fields are set first of all. Straight code only, so there are no frames to move. */
    private static void initialise(final ClassNode to, final MethodNode method, final Set<String> addedFields) {
        final InsnList code = new InsnList();
        for (AbstractInsnNode next, instruction = method.instructions.getFirst(); instruction != null; instruction = next) {
            next = instruction.getNext();
            final int opcode = instruction.getOpcode();
            if (opcode == Opcodes.RETURN && next == null) {
                break;
            }
            if (opcode < 0 || opcode >= Opcodes.IFEQ && opcode <= Opcodes.RETURN || opcode == Opcodes.IFNULL || opcode == Opcodes.IFNONNULL
                || instruction instanceof final FieldInsnNode field && opcode == Opcodes.PUTSTATIC && !(field.owner.equals(to.name) && addedFields.contains(field.name))) {
                throw new IllegalStateException("the template of " + to.name + " may only set added fields, with straight code");
            }
            method.instructions.remove(instruction);
            code.add(instruction);
        }
        MethodNode target = find(to, "<clinit>", "()V");
        if (target == null) {
            target = new MethodNode(Opcodes.ACC_STATIC, "<clinit>", "()V", null, null);
            target.instructions.add(new org.objectweb.asm.tree.InsnNode(Opcodes.RETURN));
            to.methods.add(target);
        }
        target.instructions.insert(code);
        target.maxStack = Math.max(target.maxStack, method.maxStack);
        target.maxLocals = Math.max(target.maxLocals, method.maxLocals);
    }

    private static MethodNode find(final ClassNode in, final String name, final String descriptor) {
        for (final MethodNode method : in.methods) {
            if (method.name.equals(name) && method.desc.equals(descriptor)) {
                return method;
            }
        }
        return null;
    }

    private static boolean has(final List<AnnotationNode> annotations, final String descriptor) {
        if (annotations != null) {
            for (final AnnotationNode annotation : annotations) {
                if (annotation.desc.equals(descriptor)) {
                    return true;
                }
            }
        }
        return false;
    }
}
