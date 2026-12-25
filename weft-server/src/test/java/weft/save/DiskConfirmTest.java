package weft.save;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

import java.io.IOException;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.GZIPInputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The data file of a player that gets its name before the disk confirms it. */
class DiskConfirmTest {

    @Test
    void theFileIsThereAtOnceAndTheOneBeforeStays(@TempDir final Path folder) throws IOException {
        final Path file = folder.resolve("a.dat");
        final Path old = folder.resolve("a.dat_old");
        for (int i = 0; i < 300; ++i) {
            final byte[] bytes = ("save number " + i).repeat(i + 1).getBytes(StandardCharsets.UTF_8);
            new PlayerData(folder, "a", "a", bytes, bytes.length).write();
            assertArrayEquals(bytes, unpacked(file));
            if (i == 0) {
                assertFalse(Files.exists(old));
            } else {
                assertArrayEquals(("save number " + (i - 1)).repeat(i).getBytes(StandardCharsets.UTF_8), unpacked(old));
            }
        }
        DiskConfirm.awaitAll();
        try (var files = Files.list(folder)) { // no temporary one is left
            assertEquals(List.of("a.dat", "a.dat_old"), files.map(path -> path.getFileName().toString()).sorted().toList());
        }
    }

    @Test
    void aFileThatTheDiskDidNotConfirmDoesNotBecomeTheOldOne(@TempDir final Path folder) throws IOException {
        final Path file = folder.resolve("a.dat");
        final Path old = folder.resolve("a.dat_old");
        save(folder, "first");
        save(folder, "second");
        DiskConfirm.awaitAll();
        final FileChannel closed = FileChannel.open(file); // the disk refuses: nothing can be confirmed through a closed file
        closed.close();
        DiskConfirm.later(file, "a", closed);
        save(folder, "third");
        assertArrayEquals(bytes("third"), unpacked(file));
        assertArrayEquals(bytes("first"), unpacked(old));
        DiskConfirm.awaitAll();
        save(folder, "fourth"); // the third was confirmed
        assertArrayEquals(bytes("fourth"), unpacked(file));
        assertArrayEquals(bytes("third"), unpacked(old));
        DiskConfirm.awaitAll();
    }

    @Test
    void aFileThatDidNotGetItsNameConfirmsNothing(@TempDir final Path folder) throws IOException {
        final Path file = folder.resolve("a.dat");
        final Path old = folder.resolve("a.dat_old");
        final Path aside = folder.resolve("aside");
        save(folder, "first");
        save(folder, "second");
        DiskConfirm.awaitAll();
        final FileChannel closed = FileChannel.open(file);
        closed.close();
        DiskConfirm.later(file, "a", closed); // the disk did not confirm the second
        DiskConfirm.awaitAll();
        Files.move(file, aside);
        Files.createDirectories(file.resolve("in the way"));
        save(folder, "third"); // fails, and says so
        DiskConfirm.awaitAll();
        Files.delete(file.resolve("in the way"));
        Files.delete(file);
        Files.move(aside, file);
        save(folder, "fourth");
        assertArrayEquals(bytes("fourth"), unpacked(file));
        assertArrayEquals(bytes("first"), unpacked(old)); // not the second
        DiskConfirm.awaitAll();
    }

    private static void save(final Path folder, final String text) {
        new PlayerData(folder, "a", "a", bytes(text), bytes(text).length).write();
    }

    private static byte[] bytes(final String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] unpacked(final Path file) throws IOException {
        try (GZIPInputStream in = new GZIPInputStream(Files.newInputStream(file))) {
            return in.readAllBytes();
        }
    }
}
