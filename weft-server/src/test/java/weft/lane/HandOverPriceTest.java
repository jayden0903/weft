package weft.lane;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class HandOverPriceTest {

    @Test
    void itIsDearAtOnceAndCheapAgainWithTheCalls() {
        double price = HandOver.LEAST;
        price = HandOver.next(price, 200L, 200L * 400_000L);
        assertTrue(price > 300_000.0, () -> "a tick like that is enough");
        final double dear = price;
        for (int i = 0; i < 200; ++i) {
            price = HandOver.next(price, 0L, 0L);
        }
        assertTrue(price < dear * 0.6 && price > dear * 0.4, "nobody has called for ten seconds");
        for (int i = 0; i < 10; ++i) {
            price = HandOver.next(price, 300L, 300L * 2_600L);
        }
        assertTrue(price < 4_000.0, "many cheap calls");
    }

    @Test
    void aFewCallsSayLittle() {
        assertTrue(HandOver.next(HandOver.LEAST, 1L, 1_000_000L) < 250_000.0);
        assertEquals(HandOver.LEAST, HandOver.next(HandOver.LEAST, 100L, 0L), 1.0E-6, "never below the least");
        assertEquals(HandOver.LEAST, HandOver.next(HandOver.LEAST, -5L, 10L), 1.0E-6, "other threads than before");
    }
}
