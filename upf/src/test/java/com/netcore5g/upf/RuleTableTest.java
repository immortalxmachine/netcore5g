package com.netcore5g.upf;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RuleTableTest {

    static ForwardingRule rule(long ul, long dl, String ip) {
        return new ForwardingRule("s-" + ul, ul, dl, ip, "127.0.0.1", 40000, "127.0.0.1", 9000);
    }

    @Test
    void addThenLookupByBothKeys() {
        RuleTable t = new RuleTable();
        t.add(rule(4097, 8193, "10.45.0.1"));

        RuleTable.Entry byTeid = t.byUlTeid(4097);
        assertNotNull(byTeid);
        assertEquals(8193, byTeid.rule().dlTeid());
        assertSame(byTeid, t.byUeIp("10.45.0.1"));
        assertSame(byTeid, t.byUeIp(0x0A2D0001));          // 10.45.0.1 as an int
        assertEquals(40000, byTeid.gnbAddress().getPort());
        assertFalse(byTeid.dnAddress().isUnresolved());     // resolved once at install time
        assertEquals(1, t.size());
    }

    @Test
    void deleteRemovesBothIndexes() {
        RuleTable t = new RuleTable();
        t.add(rule(1, 2, "10.45.0.9"));
        assertTrue(t.delete(1));
        assertNull(t.byUlTeid(1));
        assertNull(t.byUeIp("10.45.0.9"));
        assertEquals(0, t.size());
        assertFalse(t.delete(1)); // already gone
    }

    @Test
    void unknownLookupsReturnNull() {
        RuleTable t = new RuleTable();
        assertNull(t.byUlTeid(123));
        assertNull(t.byUeIp("10.45.1.1"));
    }

    @Test
    void reinstallWithNewIpDropsOldIpIndex() {
        RuleTable t = new RuleTable();
        t.add(rule(1, 2, "10.45.0.1"));
        t.add(rule(1, 2, "10.45.0.2"));
        assertNull(t.byUeIp("10.45.0.1"));
        assertNotNull(t.byUeIp("10.45.0.2"));
        assertEquals(1, t.size());
    }

    @Test
    void rejectsInvalidRules() {
        RuleTable t = new RuleTable();
        assertThrows(IllegalArgumentException.class, () -> t.add(rule(0, 2, "10.45.0.1")));        // teid 0
        assertThrows(IllegalArgumentException.class, () -> t.add(rule(1, 2, "not-an-ip")));
        assertThrows(IllegalArgumentException.class, () -> t.add(rule(1, 2, "300.1.1.1")));
        assertThrows(IllegalArgumentException.class,
                () -> t.add(new ForwardingRule("s", 1, 2, "10.45.0.1", "127.0.0.1", 0, "127.0.0.1", 9000)));
        assertThrows(IllegalArgumentException.class,
                () -> t.add(new ForwardingRule("s", 1, 2, "10.45.0.1", "no-such-host.invalid", 1, "127.0.0.1", 9000)));
        assertEquals(0, t.size());
    }

    @Test
    void ipv4ToInt() {
        assertEquals(0x0A2D0001, RuleTable.ipv4ToInt("10.45.0.1"));
        assertEquals(0xFFFFFFFF, RuleTable.ipv4ToInt("255.255.255.255"));
    }
}
