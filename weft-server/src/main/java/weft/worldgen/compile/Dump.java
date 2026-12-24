package weft.worldgen.compile;

import java.nio.file.Files;
import java.nio.file.Path;

/** With -Dweft.dumpGenerated=(folder): keeps the generated classes for a look at them. */
final class Dump {
    private static final String FOLDER = System.getProperty("weft.dumpGenerated");
    private static int number;

    private Dump() {
    }

    static synchronized void write(final byte[] bytes) {
        if (FOLDER != null) {
            try {
                Files.write(Path.of(FOLDER, "Generated" + number++ + ".class"), bytes);
            } catch (final java.io.IOException exception) {
                throw new java.io.UncheckedIOException(exception);
            }
        }
    }

    static void trace(final Throwable problem) {
        if (FOLDER != null) {
            problem.printStackTrace();
        }
    }
}
