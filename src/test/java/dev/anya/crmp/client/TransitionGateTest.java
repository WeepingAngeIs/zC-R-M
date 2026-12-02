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

    @Test void interruptionAcceptsCurrentContextWithoutPreviousHoldOrPendingRule() {
        TransitionGate gate = new TransitionGate();
        assertTrue(gate.update("day-plains", 0, 20, 1200, false));
        assertFalse(gate.update("cave", 5, 20, 1200, false));
        gate.reset(); // An external soundtrack ended the previous ambient selection.
        assertTrue(gate.update("night-beach", 10, 20, 1200, false));
        assertEquals("night-beach", gate.active());
        assertFalse(gate.update("forest", 11, 20, 0, true));
        assertFalse(gate.update("night-beach", 12, 20, 0, true));
        assertFalse(gate.update("forest", 13, 20, 0, true));
        assertFalse(gate.update("forest", 32, 20, 0, true));
        assertTrue(gate.update("forest", 33, 20, 0, true));
    }

    @Test void interruptionCanReturnToNoMatchWithoutRevivingOldMusic() {
        TransitionGate gate = new TransitionGate();
        gate.update("day-plains", 0, 40, 1200, false);
        gate.reset();
        assertTrue(gate.update(null, 5, 40, 0, false));
        assertNull(gate.active());
        assertFalse(gate.update("day-plains", 6, 40, 0, false));
        assertFalse(gate.update(null, 7, 40, 0, false));
        assertNull(gate.active());
    }

}
