package weft.player;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

public class JoinFilesTest {

    @Test
    void readsAllAndChangesNothing(@TempDir final Path folder) throws Exception {
        final byte[] bytes = new byte[100_000];
        new java.util.Random(1L).nextBytes(bytes);
        final Path file = Files.write(folder.resolve("a.json"), bytes);
        assertEquals(bytes.length, JoinFiles.read(file));
        assertArrayEquals(bytes, Files.readAllBytes(file));
        assertEquals(0L, JoinFiles.read(folder.resolve("nobody.json")));
        assertEquals(0L, JoinFiles.read(folder));
    }
}
