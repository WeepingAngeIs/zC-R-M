package dev.anya.crmp.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TransitionGateTest {
    @Test void startsImmediatelyThenRequiresStableContext() {
        TransitionGate gate = new TransitionGate();
        assertTrue(gate.update("beach", 0, 40, 200, false));
        assertFalse(gate.update("forest", 10, 40, 200, false));
        assertFalse(gate.update("beach", 25, 40, 200, false));
        assertFalse(gate.update("forest", 35, 40, 200, false));
        assertFalse(gate.update("forest", 75, 40, 200, false));
        assertTrue(gate.update("forest", 200, 40, 200, false));
    }

    @Test void forceSkipsMinimumButStillDebouncesBoundary() {
        TransitionGate gate = new TransitionGate();
        gate.update("desert", 0, 30, 600, false);
        assertFalse(gate.update("underwater", 10, 30, 600, true));
        assertFalse(gate.update("desert", 20, 30, 600, true));
        assertFalse(gate.update("underwater", 30, 30, 600, true));
        assertFalse(gate.update("underwater", 59, 30, 600, true));
        assertTrue(gate.update("underwater", 60, 30, 600, true));
    }

    @Test void explicitNoMatchAndResetAreTransitions() {
        TransitionGate gate = new TransitionGate();
        assertTrue(gate.update("night", 0, 10, 0, false));
        assertFalse(gate.update(null, 1, 10, 0, true));
        assertTrue(gate.update(null, 11, 10, 0, true));
        assertFalse(gate.update(null, 100, 10, 0, true));
        gate.reset();
        assertTrue(gate.update("menu", 101, 10, 0, false));
    }

}
