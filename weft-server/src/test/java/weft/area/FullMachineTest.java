package weft.area;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

class FullMachineTest {

    @Test
    void itTakesMoreToBeginThanToStay() {
        assertFalse(FullMachine.isFull(false, 0.2));
        assertTrue(FullMachine.isFull(false, 0.3));
        assertTrue(FullMachine.isFull(true, 0.2));
        assertFalse(FullMachine.isFull(true, 0.1));
    }
}
