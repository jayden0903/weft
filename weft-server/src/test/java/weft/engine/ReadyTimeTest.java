package weft.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ReadyTimeTest {

    private static long second(final String line) {
        final byte[] bytes = (line + "77 77").getBytes(StandardCharsets.US_ASCII); // what an earlier, longer line has left behind
        return ReadyTime.number(bytes, line.length(), 1);
    }

    @Test
    void theSecondNumber() {
        assertEquals(98765432109L, second("12345678901 98765432109 4711\n"));
        assertEquals(0L, second("5 0 1\n"));
        assertEquals(12L, second("5 12"));
        final byte[] line = "12 345 4711\n".getBytes(java.nio.charset.StandardCharsets.US_ASCII);
        assertEquals(12L, ReadyTime.number(line, line.length, 0));
        assertEquals(4711L, ReadyTime.number(line, line.length, 2));
        assertEquals(-1L, second("5"));
        assertEquals(-1L, second(""));
        assertEquals(-1L, ReadyTime.number(new byte[4], -1, 1));
    }
}
