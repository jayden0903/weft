package weft.compat;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.lang.reflect.Member;
import java.lang.reflect.Method;
import java.util.Arrays;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

/**
 * Plugins do not see what Weft has added to the classes of the server. ProtocolLib, Citizens, PacketEvents and many others do not ask for a member by its name, they go over all of them and take
 * the first one with the right types. The machine gives methods in any order, so one more with the same types is taken now and then. So each call of a plugin that asks a class for all its methods
 * or fields comes here, and what it gets has no {@code weft$} in it. Who asks for one of them by its name gets it.
 */
public final class OurMembers {

    private static final boolean ON = Boolean.parseBoolean(System.getProperty("weft.hidemembers", "true")); // also with weft.all=false: they are there then as well
    private static final String CLASS = "java/lang/Class";
    private static final String HERE = "weft/compat/OurMembers";

    private OurMembers() {
    }

    // ---- what plugins call

    public static Method[] getDeclaredMethods(final Class<?> type) {
        return theirs(type.getDeclaredMethods());
    }

    public static Method[] getMethods(final Class<?> type) {
        return theirs(type.getMethods());
    }

    public static Field[] getDeclaredFields(final Class<?> type) {
        return theirs(type.getDeclaredFields());
    }

    public static Field[] getFields(final Class<?> type) {
        return theirs(type.getFields());
    }

    /** The same array, in the same order, if there is nothing to leave out. It is a copy that belongs to the caller. */
    private static <T extends Member> T[] theirs(final T[] members) {
        int count = 0;
        for (final T member : members) {
            if (!isOurs(member)) {
                members[count++] = member;
            }
        }
        return count == members.length ? members : Arrays.copyOf(members, count);
    }

    private static boolean isOurs(final Member member) {
        final String name = member.getName();
        return name.startsWith("weft$") || name.startsWith("lambda$weft$") || name.startsWith("WEFT_");
    }

    // ---- when a class of a plugin is loaded

    private static boolean isAsked(final String owner, final String name, final String descriptor) {
        return owner.equals(CLASS) && switch (name) {
            case "getDeclaredMethods", "getMethods", "getDeclaredFields", "getFields" -> descriptor.startsWith("()");
            default -> false;
        };
    }

    /** Any thread. The same array if the class does not ask. */
    public static byte[] weave(final byte[] bytes) {
        if (!ON || bytes == null) {
            return bytes;
        }
        try {
            final ClassReader reader = new ClassReader(bytes);
            if (!mentions(reader)) {
                return bytes;
            }
            final ClassWriter writer = new ClassWriter(reader, 0); // one value on the stack becomes one value, as before
            reader.accept(new ClassVisitor(Opcodes.ASM9, writer) {
                @Override
                public MethodVisitor visitMethod(final int access, final String name, final String descriptor, final String signature, final String[] exceptions) {
                    return new Calls(super.visitMethod(access, name, descriptor, signature, exceptions));
                }
            }, 0);
            return writer.toByteArray();
        } catch (final RuntimeException e) { // protected against reading
            LogUtils.getLogger().warn("[weft] A class of a plugin can not be read, it sees Weft's members of the server's classes: {}", e.toString());
            return bytes;
        }
    }

    private static boolean mentions(final ClassReader reader) {
        final char[] buffer = new char[reader.getMaxStringLength()];
        for (int i = 1; i < reader.getItemCount(); ++i) {
            final int at = reader.getItem(i);
            if (at == 0 || reader.readByte(at - 1) != 10 || !CLASS.equals(reader.readClass(at, buffer))) { // a method of Class
                continue;
            }
            final int nameAndType = reader.getItem(reader.readUnsignedShort(at + 2));
            if (isAsked(CLASS, reader.readUTF8(nameAndType, buffer), reader.readUTF8(nameAndType + 2, buffer))) {
                return true;
            }
        }
        return false;
    }

    private static final class Calls extends MethodVisitor {

        Calls(final MethodVisitor next) {
            super(Opcodes.ASM9, next);
        }

        @Override
        public void visitMethodInsn(final int opcode, final String owner, final String name, final String descriptor, final boolean isInterface) {
            if (isAsked(owner, name, descriptor)) {
                super.visitMethodInsn(Opcodes.INVOKESTATIC, HERE, name, withClass(descriptor), false);
            } else {
                super.visitMethodInsn(opcode, owner, name, descriptor, isInterface);
            }
        }

        /** {@code Class::getDeclaredMethods} */
        @Override
        public void visitInvokeDynamicInsn(final String name, final String descriptor, final Handle bootstrap, final Object... arguments) {
            final Object[] now = arguments.clone();
            for (int i = 0; i < now.length; ++i) {
                if (now[i] instanceof final Handle handle && isAsked(handle.getOwner(), handle.getName(), handle.getDesc())) {
                    now[i] = new Handle(Opcodes.H_INVOKESTATIC, HERE, handle.getName(), withClass(handle.getDesc()), false);
                }
            }
            super.visitInvokeDynamicInsn(name, descriptor, bootstrap, now);
        }

        private static String withClass(final String descriptor) {
            return "(L" + CLASS + ";)" + descriptor.substring(2);
        }
    }
}
