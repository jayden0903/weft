package weft.area;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.nio.charset.Charset;
import java.nio.charset.StandardCharsets;
import java.util.Random;
import org.junit.jupiter.api.Test;

/** What people write into config/weft.properties, with the programs that they have. Whoever asks for one thread has to get it. */
class OneThreadFileTest {

    private static String in(final String text, final Charset charset) {
        return OneThread.valueIn(text.getBytes(charset));
    }

    @Test
    void asTheServerWritesIt() {
        assertEquals("false", in("# If you think that: true, and start again.\none-thread=false\n", StandardCharsets.UTF_8));
        assertEquals("true", in("# If you think that: true, and start again.\none-thread=true\n", StandardCharsets.UTF_8));
    }

    @Test
    void fromAllKindsOfEditors() {
        assertEquals("true", in("\uFEFFone-thread=true\r\n", StandardCharsets.UTF_8)); // Notepad
        assertEquals("true", in("\uFEFFone-thread=true\r\n", StandardCharsets.UTF_16LE)); // PowerShell
        assertEquals("true", in("one-thread=true\n", StandardCharsets.UTF_16)); // the mark is written by Java
        assertEquals("true", in("# \uD55C\uAE00\none-thread=true", Charset.forName("x-windows-949")));
        assertEquals("true", in("path=C:\\users \\uZZ\r  one-thread : TRUE  \r", StandardCharsets.UTF_8));
    }

    @Test
    void withARemark() {
        assertEquals("true", in("one-thread=true # because of the lag", StandardCharsets.UTF_8));
        assertEquals("yes", in("one-thread = yes", StandardCharsets.UTF_8));
        assertEquals("ture", in("one-thread=ture", StandardCharsets.UTF_8));
        assertEquals("", in("one-thread=\nother=true", StandardCharsets.UTF_8));
    }

    @Test
    void theLastLineCounts() {
        assertEquals("true", in("one-thread=false\n#one-thread=false\none-thread=true\nnone-thread=false\n", StandardCharsets.UTF_8));
    }

    @Test
    void whatSaysNothing() {
        assertNull(in("", StandardCharsets.UTF_8));
        assertNull(in("# one-thread=true\none_thread=true\n", StandardCharsets.UTF_8));
        final byte[] damaged = new byte[4096];
        new Random(7).nextBytes(damaged);
        assertNull(OneThread.valueIn(damaged));
        assertNull(OneThread.valueIn(new byte[300]));
    }
}
