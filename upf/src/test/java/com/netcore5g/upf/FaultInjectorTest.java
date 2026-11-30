package com.netcore5g.upf;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class FaultInjectorTest {

    @Test
    void noFaultByDefault() {
        FaultInjector f = new FaultInjector();
        assertFalse(f.shouldDrop());
        assertEquals(0, f.delayMs());
        assertEquals("none", f.describe());
    }

    @Test
    void dropRateOneDropsEverythingAndZeroNothing() {
        FaultInjector f = new FaultInjector();
        f.drop(1.0, 60_000);
        for (int i = 0; i < 10_000; i++) assertTrue(f.shouldDrop());
        f.drop(0.0, 60_000);
        for (int i = 0; i < 10_000; i++) assertFalse(f.shouldDrop());
    }

    @Test
    void dropHalfIsRoughlyHalf() {
        FaultInjector f = new FaultInjector();
        f.drop(0.5, 60_000);
        int dropped = 0;
        for (int i = 0; i < 100_000; i++) if (f.shouldDrop()) dropped++;
        assertTrue(dropped > 45_000 && dropped < 55_000, "dropped=" + dropped);
    }

    @Test
    void delayAndClear() {
        FaultInjector f = new FaultInjector();
        f.delay(20, 60_000);
        assertEquals(20, f.delayMs());
        assertFalse(f.shouldDrop());
        assertTrue(f.describe().startsWith("delay"));
        f.clear();
        assertEquals(0, f.delayMs());
    }

    @Test
    void faultExpiresByItself() throws InterruptedException {
        FaultInjector f = new FaultInjector();
        f.drop(1.0, 50);
        assertTrue(f.shouldDrop());
        Thread.sleep(120);
        assertFalse(f.shouldDrop());
        assertEquals("none", f.describe());
    }

    @Test
    void rejectsBadParameters() {
        FaultInjector f = new FaultInjector();
        assertThrows(IllegalArgumentException.class, () -> f.drop(1.5, 1000));
        assertThrows(IllegalArgumentException.class, () -> f.drop(Double.NaN, 1000));
        assertThrows(IllegalArgumentException.class, () -> f.drop(0.5, 0));
        assertThrows(IllegalArgumentException.class, () -> f.delay(-1, 1000));
    }
}
