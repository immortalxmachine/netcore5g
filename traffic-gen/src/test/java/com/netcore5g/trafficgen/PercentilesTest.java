package com.netcore5g.trafficgen;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PercentilesTest {

    @Test
    void oneToHundred() {
        long[] a = new long[100];
        for (int i = 0; i < 100; i++) a[i] = 100 - i;   // reversed on purpose
        Percentiles.sort(a, 100);
        assertEquals(50, Percentiles.nearestRank(a, 100, 50));
        assertEquals(95, Percentiles.nearestRank(a, 100, 95));
        assertEquals(99, Percentiles.nearestRank(a, 100, 99));
        assertEquals(100, Percentiles.nearestRank(a, 100, 100));
        assertEquals(1, Percentiles.nearestRank(a, 100, 0.5));
    }

    @Test
    void smallArrayNearestRank() {
        long[] a = {15, 20, 35, 40, 50};          // classic textbook example
        assertEquals(20, Percentiles.nearestRank(a, 5, 30));
        assertEquals(20, Percentiles.nearestRank(a, 5, 40));
        assertEquals(35, Percentiles.nearestRank(a, 5, 50));
        assertEquals(50, Percentiles.nearestRank(a, 5, 99));
    }

    @Test
    void singleSampleIsEveryPercentile() {
        long[] a = {7};
        assertEquals(7, Percentiles.nearestRank(a, 1, 50));
        assertEquals(7, Percentiles.nearestRank(a, 1, 99));
    }

    @Test
    void onlyCountPrefixIsUsed() {
        long[] a = {3, 1, 2, 999, 999};           // last two are unused preallocated slots
        Percentiles.sort(a, 3);
        assertEquals(3, Percentiles.nearestRank(a, 3, 100));
        assertEquals(999, a[3]);                   // untouched
    }

    @Test
    void emptyAndInvalid() {
        assertEquals(-1, Percentiles.nearestRank(new long[10], 0, 50));
        assertThrows(IllegalArgumentException.class, () -> Percentiles.nearestRank(new long[]{1}, 1, 0));
        assertThrows(IllegalArgumentException.class, () -> Percentiles.nearestRank(new long[]{1}, 1, 101));
    }
}
