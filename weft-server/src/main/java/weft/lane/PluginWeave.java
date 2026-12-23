package weft.lane;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;

/** Only with {@link PluginCount#ON}: puts a look at the receiver before each call that a plugin's class makes on the server's things. */
public final class PluginWeave {

    private static final String COUNT = "weft/lane/PluginCount";
    /** Class names of plugins, for {@link PluginSampler}. */
    static final Map<String, String> CLASSES = new ConcurrentHashMap<>();

    private PluginWeave() {
    }

    public static byte[] weave(final String plugin, final byte[] bytes) {
        try {
            final ClassReader reader = new ClassReader(bytes);
            CLASSES.put(reader.getClassName().replace('/', '.'), plugin);
            final ClassNode node = new ClassNode();
            reader.accept(node, 0);
            boolean changed = false;
            for (final MethodNode method : node.methods) {
                int locals = method.maxLocals;
                for (AbstractInsnNode at = method.instructions.getFirst(); at != null; at = at.getNext()) {
                    if (!(at instanceof final MethodInsnNode call) || !wanted(call.owner)) continue;
                    if (call.getOpcode() == Opcodes.INVOKESTATIC) {
                        if (!call.owner.equals("org/bukkit/Bukkit")) continue;
                        final InsnList add = new InsnList();
                        add.add(new LdcInsnNode(call.name));
                        add.add(new MethodInsnNode(Opcodes.INVOKESTATIC, COUNT, "touchServer", "(Ljava/lang/String;)V", false));
                        method.instructions.insertBefore(call, add);
                        changed = true;
                        continue;
                    }
                    if (call.getOpcode() == Opcodes.INVOKESPECIAL) continue;
                    locals = Math.max(locals, method.maxLocals + look(method, call));
                    changed = true;
                }
                method.maxLocals = locals;
            }
            if (!changed) return bytes;
            final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            node.accept(writer);
            return writer.toByteArray();
        } catch (final RuntimeException e) { // a method that gets too large, a class that is protected against reading
            PluginCount.LOGGER.info("[weft] a class of {} is counted without its touches: {}", plugin, e.toString());
            return bytes;
        }
    }

    /** The arguments go to variables that the method does not have yet, the receiver is looked at, and everything goes back. */
    private static int look(final MethodNode method, final MethodInsnNode call) {
        final Type[] arguments = Type.getArgumentTypes(call.desc);
        final int[] slots = new int[arguments.length];
        int size = 0;
        for (int i = 0; i < arguments.length; ++i) {
            slots[i] = method.maxLocals + size;
            size += arguments[i].getSize();
        }
        final InsnList add = new InsnList();
        for (int i = arguments.length - 1; i >= 0; --i) add.add(new VarInsnNode(arguments[i].getOpcode(Opcodes.ISTORE), slots[i]));
        add.add(new InsnNode(Opcodes.DUP));
        final boolean world = call.owner.equals("org/bukkit/World");
        if (world && arguments.length >= 2 && arguments[0] == Type.INT_TYPE && arguments[1] == Type.INT_TYPE) {
            add.add(new VarInsnNode(Opcodes.ILOAD, slots[0]));
            add.add(new VarInsnNode(Opcodes.ILOAD, slots[arguments.length > 2 && arguments[2] == Type.INT_TYPE ? 2 : 1]));
            add.add(new LdcInsnNode(call.name));
            add.add(new MethodInsnNode(Opcodes.INVOKESTATIC, COUNT, "touchAt", "(Ljava/lang/Object;IILjava/lang/String;)V", false));
        } else {
            add.add(new LdcInsnNode(call.name));
            add.add(new MethodInsnNode(Opcodes.INVOKESTATIC, COUNT, "touch", "(Ljava/lang/Object;Ljava/lang/String;)V", false));
            if (world && arguments.length >= 1 && arguments[0].getDescriptor().equals("Lorg/bukkit/Location;")) {
                add.add(new VarInsnNode(Opcodes.ALOAD, slots[0]));
                add.add(new LdcInsnNode(call.name.startsWith("getNearby") || call.name.startsWith("getHighest") ? call.name : "getNearby or " + call.name));
                add.add(new MethodInsnNode(Opcodes.INVOKESTATIC, COUNT, "touch", "(Ljava/lang/Object;Ljava/lang/String;)V", false));
            }
        }
        for (int i = 0; i < arguments.length; ++i) add.add(new VarInsnNode(arguments[i].getOpcode(Opcodes.ILOAD), slots[i]));
        method.instructions.insertBefore(call, add);
        return size;
    }

    private static boolean wanted(final String owner) {
        if (owner.startsWith("org/bukkit/")) {
            final String rest = owner.substring(11);
            return rest.equals("Bukkit") || rest.equals("Server") || rest.equals("World") || rest.equals("Chunk") || rest.equals("Location") || rest.startsWith("entity/")
                || rest.startsWith("block/") && !rest.startsWith("block/data/") || rest.startsWith("inventory/") && rest.contains("Inventory") || rest.startsWith("craftbukkit/");
        }
        return owner.startsWith("net/minecraft/world/") || owner.startsWith("net/minecraft/server/");
    }
}
