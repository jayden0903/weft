package weft.compat;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassWriter;

/**
 * Recognises a class of a plugin. Paper writes the jars of plugins again before it loads them, so the bytes differ from
 * those of the release. This sum leaves out debug data and the order of the constant pool, and is the same for both.
 */
public final class ClassSum {

    private ClassSum() {
    }

    /** 16 hexadecimal digits. */
    public static String of(final byte[] classFile) {
        final ClassWriter writer = new ClassWriter(0);
        new ClassReader(classFile).accept(writer, ClassReader.SKIP_DEBUG);
        return hex(writer.toByteArray());
    }

    /** One sum for several, in this order. */
    public static String of(final String... sums) {
        return hex(String.join(",", sums).getBytes(StandardCharsets.US_ASCII));
    }

    private static String hex(final byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes), 0, 8);
        } catch (final NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
