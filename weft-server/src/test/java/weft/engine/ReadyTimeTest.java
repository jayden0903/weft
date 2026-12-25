package weft.engine;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

class ReadyTimeTest {

    private static long second(final String line) {
        final byte[] bytes = (line + "77 77").getBytes(StandardCharsets.US_ASCII); // what an earlier, longer line has left behind
        return ReadyTime.second(bytes, line.length());
    }

    @Test
    void theSecondNumber() {
        assertEquals(98765432109L, second("12345678901 98765432109 4711\n"));
        assertEquals(0L, second("5 0 1\n"));
        assertEquals(12L, second("5 12"));
        assertEquals(-1L, second("5"));
        assertEquals(-1L, second(""));
        assertEquals(-1L, ReadyTime.second(new byte[4], -1));
    }
}
