package com.netcore5g.amf;

import com.netcore5g.amf.service.UeContext;
import com.netcore5g.amf.service.UeState;
import org.junit.jupiter.api.Test;

import static com.netcore5g.amf.service.UeState.*;
import static org.junit.jupiter.api.Assertions.*;

class UeStateMachineTest {

    @Test
    void legalTransitions() {
        assertTrue(DEREGISTERED.canMoveTo(REGISTERING));
        assertTrue(REGISTERING.canMoveTo(REGISTERED));
        assertTrue(REGISTERING.canMoveTo(DEREGISTERED)); // failure rollback
        assertTrue(REGISTERED.canMoveTo(DEREGISTERED));
    }

    @Test
    void illegalTransitions() {
        assertFalse(DEREGISTERED.canMoveTo(REGISTERED)); // can't skip REGISTERING
        assertFalse(REGISTERED.canMoveTo(REGISTERING));
        for (UeState s : UeState.values()) assertFalse(s.canMoveTo(s), "no self-loops: " + s);
    }

    @Test
    void contextEnforcesTransitions() {
        UeContext ue = new UeContext("imsi-001010000000001");
        assertEquals(DEREGISTERED, ue.state());
        assertThrows(IllegalStateException.class, () -> ue.moveTo(REGISTERED));
        ue.moveTo(REGISTERING);
        ue.moveTo(REGISTERED);
        assertEquals(REGISTERED, ue.state());
    }
}
