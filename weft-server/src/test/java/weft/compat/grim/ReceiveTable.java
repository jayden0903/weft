package weft.compat.grim;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import sun.misc.Unsafe;

/**
 * Finds out which listeners and checks of GrimAC can do something with which packet of a client, by running them. Everything that a method does, except to ask for the type of the packet and to
 * compare it, is replaced by an end: reading a field, calling something, making something. A method that comes to its last line all the same has done nothing, and
 * always will with this type of packet, whatever the state of the player is.
 *
 * <p>{@code main} with the jars of GrimAC and ViaVersion prints the table for {@link Listeners}. {@link PassPartTest} compares it.</p>
 */
public final class ReceiveTable {

    /** Marks one that may do something with every packet. */
    static final String ALL = "@all";

    private static final String GRIM = "ac/grim/grimac/";
    private static final String TYPES = GRIM + "shaded/com/github/retrooper/packetevents/protocol/packettype/PacketType";
    private static final String CLIENT = TYPES + "$Play$Client";
    private static final String ASKS_TYPE = "(L" + TYPES + "Common;)Z";
    private static final String EVENT = GRIM + "shaded/com/github/retrooper/packetevents/event/simple/PacketPlayReceiveEvent";
    private static final String STATE = GRIM + "shaded/com/github/retrooper/packetevents/protocol/ConnectionState";
    static final String LISTENER = GRIM + "shaded/com/github/retrooper/packetevents/event/PacketListenerAbstract", CHECK = GRIM + "checks/type/PacketReceiveListener", EARLY = GRIM + "checks/type/PreViaPacketReceiveListener";
    private static final String SELF = Type.getInternalName(ReceiveTable.class);

    private static final class Acts extends RuntimeException {
        Acts() {
            super(null, null, false, false);
        }
    }

    private static final Acts ACTS = new Acts();
    private static final Set<String> TICKS = Set.of("CLIENT_TICK_END", "PLAYER_FLYING", "PLAYER_POSITION", "PLAYER_ROTATION", "PLAYER_POSITION_AND_ROTATION");

    private ReceiveTable() {
    }

    /** Called by the changed methods in place of what they would do. */
    public static void acts() {
        throw ACTS;
    }

    /** For GrimAC's {@code isTickPacket}, which is false for every other type, whatever it asks the player first. */
    public static boolean ticks(final Object check, final Object type) {
        if (TICKS.contains(((Enum<?>) type).name())) {
            throw ACTS;
        }
        return false;
    }

    /** The same for {@code isUpdate}. */
    public static boolean updates(final Object check, final Object type) {
        final String name = ((Enum<?>) type).name();
        if (name.equals("PONG") || name.equals("WINDOW_CONFIRMATION")) {
            throw ACTS;
        }
        return ticks(check, type);
    }

    private static boolean onlyLooks(final AbstractInsnNode instruction, final String method) {
        return switch (instruction) {
            case final FieldInsnNode field -> switch (field.getOpcode()) {
                case Opcodes.GETFIELD -> field.name.equals("player") && field.desc.equals('L' + GRIM + "player/GrimPlayer;");
                case Opcodes.GETSTATIC -> (field.owner.startsWith(TYPES + '$') || field.owner.equals(STATE)) && field.desc.equals('L' + field.owner + ';'); // one of the types
                default -> false;
            };
            case final MethodInsnNode call -> (call.name.equals("getPacketType") || call.name.equals("getConnectionState")) && call.desc.startsWith("()") || call.getOpcode() == Opcodes.INVOKESTATIC && call.desc.equals(ASKS_TYPE) && (call.name.equals("isFlying") || call.name.equals("isAnimation") || call.name.equals("isTransaction") || call.name.equals("isAsync"))
                || call.getOpcode() == Opcodes.INVOKESPECIAL && call.name.equals(method);
            default -> {
                final int opcode = instruction.getOpcode();
                yield switch (opcode) {
                    case Opcodes.NEW, Opcodes.NEWARRAY, Opcodes.ANEWARRAY, Opcodes.MULTIANEWARRAY, Opcodes.INVOKEDYNAMIC, Opcodes.MONITORENTER, Opcodes.MONITOREXIT, Opcodes.ATHROW -> false;
                    default -> !(opcode >= Opcodes.IALOAD && opcode <= Opcodes.SALOAD || opcode >= Opcodes.IASTORE && opcode <= Opcodes.SASTORE);
                };
            }
        };
    }

    private static byte[] change(final byte[] bytes, final String method) {
        final ClassNode node = new ClassNode();
        new ClassReader(bytes).accept(node, 0);
        for (final MethodNode in : node.methods) {
            if (!in.name.equals(method)) {
                continue;
            }
            for (final AbstractInsnNode instruction : in.instructions.toArray()) {
                if (instruction instanceof final MethodInsnNode call && (call.name.startsWith("isTickPacket") || call.name.equals("isUpdate")) && call.desc.equals(ASKS_TYPE)) {
                    in.instructions.set(call, new MethodInsnNode(Opcodes.INVOKESTATIC, SELF, call.name.equals("isUpdate") ? "updates" : "ticks", "(Ljava/lang/Object;Ljava/lang/Object;)Z", false));
                } else if (!onlyLooks(instruction, method)) {
                    in.instructions.insertBefore(instruction, new MethodInsnNode(Opcodes.INVOKESTATIC, SELF, "acts", "()V", false));
                }
            }
        }
        final ClassWriter writer = new ClassWriter(0);
        node.accept(writer);
        return writer.toByteArray();
    }

    /** @param base what all of them are, with this method */
    static Map<String, TreeSet<String>> make(final Path grim, final Path via, final String base, final String method) throws Exception {
        final Map<String, ClassReader> all = new HashMap<>();
        try (JarFile jar = new JarFile(grim.toFile())) {
            for (final JarEntry entry : jar.stream().filter(e -> e.getName().startsWith(GRIM) && e.getName().endsWith(".class")).toList()) {
                final ClassReader reader = new ClassReader(jar.getInputStream(entry).readAllBytes());
                all.put(reader.getClassName(), reader);
            }
        }
        final Field field = Unsafe.class.getDeclaredField("theUnsafe");
        field.setAccessible(true);
        final Unsafe unsafe = (Unsafe) field.get(null);
        final Map<String, TreeSet<String>> out = new TreeMap<>();
        try (URLClassLoader loader = new URLClassLoader(new URL[] {grim.toUri().toURL(), via.toUri().toURL()}, ReceiveTable.class.getClassLoader()) {
            @Override
            protected Class<?> findClass(final String name) throws ClassNotFoundException {
                final ClassReader reader = all.get(name.replace('.', '/'));
                if (reader == null) {
                    return super.findClass(name);
                }
                final byte[] bytes = change(reader.b, method);
                return this.defineClass(name, bytes, 0, bytes.length);
            }
        }) {
            final Object[] types = Class.forName(CLIENT.replace('/', '.'), true, loader).getEnumConstants();
            final Class<?> event = Class.forName(EVENT.replace('/', '.'), false, loader);
            final Object play = Class.forName(STATE.replace('/', '.'), true, loader).getField("PLAY").get(null);
            final Field type = event.getSuperclass().getSuperclass().getDeclaredField("packetType"), state = event.getSuperclass().getSuperclass().getDeclaredField("connectionState");
            type.setAccessible(true);
            state.setAccessible(true);
            final Class<?> of = Class.forName(base.replace('/', '.'), false, loader);
            final Method call = of.getMethod(method, event.getSuperclass());
            for (final ClassReader reader : all.values()) {
                if ((reader.getAccess() & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_INTERFACE)) != 0 || !PassPartTest.is(all, reader.getClassName(), base)) {
                    continue;
                }
                final TreeSet<String> acts = new TreeSet<>();
                final Class<?> check = Class.forName(reader.getClassName().replace('/', '.'), false, loader);
                Object blank = null;
                try {
                    blank = unsafe.allocateInstance(check);
                } catch (final Throwable e) { // its static fields need a server
                    acts.add(ALL);
                }
                for (int i = 0; blank != null && i < types.length; ++i) {
                    final Object packet = unsafe.allocateInstance(event);
                    type.set(packet, types[i]);
                    state.set(packet, play);
                    try {
                        call.invoke(blank, packet);
                    } catch (final InvocationTargetException e) {
                        acts.add(((Enum<?>) types[i]).name());
                    }
                }
                if (acts.size() == types.length) {
                    acts.clear();
                    acts.add(ALL);
                }
                out.put(reader.getClassName().substring(GRIM.length()).replace('/', '.'), acts);
            }
        }
        return out;
    }

    static String text(final Map<String, TreeSet<String>> table) {
        final StringBuilder out = new StringBuilder();
        table.forEach((name, types) -> out.append(name).append(':').append(types.isEmpty() ? "" : " " + String.join(" ", types)).append('\n'));
        return out.toString();
    }

    public static void main(final String[] args) throws Exception {
        final Path grim = Path.of(args[0]), via = Path.of(args[1]);
        System.out.println(text(make(grim, via, LISTENER, "onPacketReceive")).indent(8) + "\n" + text(make(grim, via, CHECK, "onPacketReceive")).indent(8) + "\n"
            + text(make(grim, via, EARLY, "onPreViaPacketReceive")).indent(8));
    }
}
