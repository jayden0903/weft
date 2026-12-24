package weft.lane;

import com.mojang.logging.LogUtils;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.bukkit.plugin.Plugin;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.InsnList;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.InvokeDynamicInsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.slf4j.Logger;
import weft.Switch;
import weft.area.Areas;

/**
 * Plugins that go around the API. The objects of the API ask who has to rest ({@link Api}), the classes of the server do not. So each method of a plugin that uses these gets one more call at its
 * beginning when its class is loaded: {@link Api#serverClasses}, after which everything rests until the lane turn is over. A method that is not used while areas run costs nothing, whatever else the
 * plugin does. Reflection is asked at the place, with the object it is used on ({@link Api#reflect}). The jar of the plugin stays as it is.
 *
 * <ul>
 * <li>The same for handles ({@link Api#handle}), which ProtocolLib uses several times for each packet: only what they are used on tells whether anybody has to rest</li>
 * <li>In a class that extends one of the server, such as the entities of an NPC plugin, {@link Api#extended}: they do what the server's own classes do, and the server's gates are in their way</li>
 * <li>Classes that a plugin generates while it runs are not seen. For such a plugin there is {@code -Dweft.lane.exact=Name,Name}: everything rests whenever it hears an event</li>
 * </ul>
 */
public final class PluginClasses {

    private static final Logger LOGGER = LogUtils.getLogger();
    public static final Switch SWITCH = Switch.of("lane.weave", true);
    private static final boolean ON = Areas.ENABLED && SWITCH.enabled();
    private static final Set<String> EXACT = new HashSet<>(List.of(System.getProperty("weft.lane.exact", "").split(",")));
    private static final boolean ANY_EXACT = !EXACT.equals(Set.of(""));

    private static final String API = "weft/lane/Api";
    /** Packages and classes of the server whose objects never change, belong to nobody, or may be used from any thread. */
    private static final String[] FREE = {
        "net/minecraft/network/", "net/minecraft/resources/", "net/minecraft/nbt/", "net/minecraft/core/", "net/minecraft/util/", "net/minecraft/sounds/", "net/minecraft/tags/", "net/minecraft/ChatFormatting",
        "net/minecraft/SharedConstants", "net/minecraft/server/network/", "net/minecraft/world/phys/", "net/minecraft/world/level/block/", "net/minecraft/world/level/material/", "net/minecraft/world/item/Items",
        "net/minecraft/world/entity/EntityType", "net/minecraft/world/entity/EquipmentSlot", "net/minecraft/world/entity/Pose", "net/minecraft/world/entity/ai/attributes/Attributes", "net/minecraft/world/entity/player/ProfilePublicKey",
        "net/minecraft/world/level/GameType", "net/minecraft/world/level/ChunkPos", "org/bukkit/craftbukkit/inventory/CraftItemStack", "org/bukkit/craftbukkit/util/", "org/bukkit/craftbukkit/block/data/"
    };
    /** But these are not. */
    private static final String[] NOT_FREE = {"net/minecraft/world/level/block/entity/", "net/minecraft/world/level/block/Block", "net/minecraft/server/network/ServerGamePacketListenerImpl", "org/bukkit/craftbukkit/util/CraftNBT"};
    /** Members that never change, or that lead to a connection, over which anybody may send. */
    private static final Set<String> FREE_MEMBERS = Set.of("connection", "send", "sendPacket", "getId", "getUUID", "getStringUUID", "getGameProfile", "getBukkitEntity", "getBukkitStack", "getCraftServer", "getServer", "getWorld", "getType", "<init>", "values",
        "valueOf", "ordinal", "name", "registryAccess", "dimension");

    private PluginClasses() {
    }

    /** Called for every class of a plugin when it is loaded, with the server's names in it. */
    public static byte[] weave(final String plugin, final byte[] loaded) {
        final byte[] bytes = weft.compat.OurMembers.weave(loaded);
        if (!ON || bytes == null) {
            return bytes;
        }
        try {
            final ClassReader reader = new ClassReader(bytes);
            if (!mentions(reader)) {
                return bytes;
            }
            final ClassNode node = new ClassNode();
            reader.accept(node, 0);
            final boolean extended = isServer(node.superName) || node.interfaces.stream().anyMatch(PluginClasses::isServer);
            boolean changed = false;
            for (final MethodNode method : node.methods) {
                changed |= weave(method, extended);
            }
            if (!changed) {
                return bytes;
            }
            final ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS); // no jump is added, so the frames stay as they are
            node.accept(writer);
            return writer.toByteArray();
        } catch (final RuntimeException e) { // a method that gets too large, or a class that is protected against reading
            LOGGER.warn("[weft-lane] A class of {} can not be followed: {}. If it changes the world in listeners, start the server with -Dweft.lane.exact={}", plugin, e.toString(), plugin);
            return bytes;
        }
    }

    private static boolean mentions(final ClassReader reader) {
        final char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); ++i) {
            final int at = reader.getItem(i);
            if (at != 0 && reader.readByte(at - 1) == 7) { // a class
                final String name = reader.readUTF8(at, buffer);
                if (isServer(name) || name.equals("java/lang/reflect/Method") || name.equals("java/lang/reflect/Field") || isHandle(name)) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean weave(final MethodNode method, final boolean extended) {
        if (method.instructions.size() == 0) {
            return false;
        }
        boolean touches = false;
        boolean changed = false;
        int locals = method.maxLocals;
        for (AbstractInsnNode at = method.instructions.getFirst(); at != null; at = at.getNext()) {
            if (at instanceof final MethodInsnNode call) {
                if (touches(call.owner, call.name)) {
                    touches = true;
                } else if (isHandle(call.owner) && !isLookup(call)) {
                    locals = Math.max(locals, method.maxLocals + handle(method, call));
                    changed = true;
                } else if (isReflection(call)) {
                    locals = Math.max(locals, method.maxLocals + reflection(method, call));
                    changed = true;
                }
            } else if (at instanceof final FieldInsnNode field) {
                touches |= touches(field.owner, field.name);
            } else if (at instanceof final InvokeDynamicInsnNode dynamic) {
                for (final Object argument : dynamic.bsmArgs) {
                    touches |= argument instanceof final Handle handle && touches(handle.getOwner(), handle.getName());
                }
            }
        }
        if (touches && !method.name.equals("<init>") && !method.name.equals("<clinit>")) {
            final InsnList first = new InsnList();
            if (extended && (method.access & Opcodes.ACC_STATIC) == 0) {
                first.add(new VarInsnNode(Opcodes.ALOAD, 0));
                first.add(new MethodInsnNode(Opcodes.INVOKESTATIC, API, "extended", "(Ljava/lang/Object;)V", false));
            } else {
                first.add(new MethodInsnNode(Opcodes.INVOKESTATIC, API, "serverClasses", "()V", false));
            }
            method.instructions.insert(first);
            changed = true;
        }
        method.maxLocals = locals;
        return changed;
    }

    /** The member and the object are on the stack, with something above them that goes to a new variable meanwhile. */
    private static int reflection(final MethodNode method, final MethodInsnNode call) {
        final Type[] arguments = Type.getArgumentTypes(call.desc);
        final InsnList add = new InsnList();
        final Type above = arguments.length == 2 ? arguments[1] : null;
        if (above != null) {
            add.add(new VarInsnNode(above.getOpcode(Opcodes.ISTORE), method.maxLocals));
        }
        add.add(new InsnNode(Opcodes.DUP2));
        add.add(new MethodInsnNode(Opcodes.INVOKESTATIC, API, "reflect", "(Ljava/lang/reflect/Member;Ljava/lang/Object;)V", false));
        if (above != null) {
            add.add(new VarInsnNode(above.getOpcode(Opcodes.ILOAD), method.maxLocals));
        }
        method.instructions.insertBefore(call, add);
        return above == null ? 0 : above.getSize();
    }

    /** What a handle is used on stands among its arguments: they go to new variables, are looked at, and come back. */
    private static int handle(final MethodNode method, final MethodInsnNode call) {
        final Type[] arguments = Type.getArgumentTypes(call.desc);
        final InsnList store = new InsnList();
        final InsnList ask = new InsnList();
        final InsnList load = new InsnList();
        int local = method.maxLocals;
        for (final Type argument : arguments) {
            store.insert(new VarInsnNode(argument.getOpcode(Opcodes.ISTORE), local)); // the last one is on top
            load.add(new VarInsnNode(argument.getOpcode(Opcodes.ILOAD), local));
            if (argument.getSort() == Type.OBJECT || argument.getSort() == Type.ARRAY && call.owner.equals("java/lang/invoke/MethodHandle") && argument.getElementType().getSort() == Type.OBJECT) {
                ask.add(new VarInsnNode(Opcodes.ALOAD, local));
                ask.add(new MethodInsnNode(Opcodes.INVOKESTATIC, API, "handle", "(Ljava/lang/Object;)V", false));
            }
            local += argument.getSize();
        }
        if (ask.size() == 0) { // it may be bound to an object
            if (call.owner.equals("java/lang/invoke/MethodHandle")) {
                method.instructions.insertBefore(call, new MethodInsnNode(Opcodes.INVOKESTATIC, API, "serverClasses", "()V", false));
            }
            return 0;
        }
        method.instructions.insertBefore(call, store);
        method.instructions.insertBefore(call, ask);
        method.instructions.insertBefore(call, load);
        return local - method.maxLocals;
    }

    private static boolean isReflection(final MethodInsnNode call) {
        return call.owner.equals("java/lang/reflect/Method") && call.name.equals("invoke")
            || call.owner.equals("java/lang/reflect/Field") && call.desc.startsWith("(Ljava/lang/Object;") && !call.name.equals("equals");
    }

    private static boolean isHandle(final String owner) {
        return owner.equals("java/lang/invoke/MethodHandle") || owner.equals("java/lang/invoke/VarHandle") || owner.equals("sun/misc/Unsafe") || owner.equals("jdk/internal/misc/Unsafe");
    }

    private static boolean isLookup(final MethodInsnNode call) {
        return !call.name.startsWith("invoke") && !call.name.startsWith("get") && !call.name.startsWith("set") && !call.name.startsWith("put") && !call.name.startsWith("compareAnd") && !call.name.startsWith("weakCompare")
            || call.name.endsWith("Offset") || call.name.endsWith("Base") || call.name.endsWith("IndexScale");
    }

    private static boolean isServer(@javax.annotation.Nullable final String name) {
        return name != null && (name.startsWith("net/minecraft/") || name.startsWith("org/bukkit/craftbukkit/") || name.startsWith("ca/spottedleaf/moonrise/"));
    }

    private static boolean touches(final String owner, final String member) {
        if (!isServer(owner) || FREE_MEMBERS.contains(member)) {
            return false;
        }
        for (final String name : NOT_FREE) {
            if (owner.startsWith(name) && !owner.startsWith("net/minecraft/world/level/block/Blocks")) {
                return true;
            }
        }
        for (final String name : FREE) {
            if (owner.startsWith(name)) {
                return false;
            }
        }
        return !owner.startsWith("org/bukkit/craftbukkit/"); // they ask themselves, and what getHandle returns is a class of the server again
    }

    /** Whether an object of this class may belong to an area, and does not ask by itself. */
    static final ClassValue<Boolean> OF_AREAS = new ClassValue<>() {
        @Override
        protected Boolean computeValue(final Class<?> type) {
            for (Class<?> at = type; at != null; at = at.getSuperclass()) { // a plugin may have extended it
                final String name = at.getName().replace('.', '/');
                if (isServer(name)) {
                    return touches(name, "?");
                }
            }
            return false;
        }
    };

    /** Before a listener of this plugin runs, while areas run. */
    public static void beforeListener(final Plugin plugin) {
        if (ANY_EXACT && EXACT.contains(plugin.getName())) {
            Api.serverClasses();
        }
    }
}
