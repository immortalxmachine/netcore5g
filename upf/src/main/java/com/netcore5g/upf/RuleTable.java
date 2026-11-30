package com.netcore5g.upf;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.UnknownHostException;
import java.nio.ByteBuffer;
import java.util.Collection;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The UPF's forwarding table, with two indexes:
 *  - by ulTeid : used on the UPLINK  (GTP-U packet from the gNB carries the TEID)
 *  - by UE IP  : used on the DOWNLINK (packet from the DN carries the UE's IP address)
 *
 * WHY ConcurrentHashMap AND NOT HashMap + synchronized:
 *  - Many worker threads look rules up for EVERY packet, while the control thread only
 *    occasionally installs/deletes. ConcurrentHashMap.get() takes no lock at all, so packet
 *    lookups never wait for each other or for a rule install.
 *  - A plain HashMap being modified while another thread reads it is undefined behaviour:
 *    readers can see a half-resized table, miss entries, or (in old JDKs) loop forever.
 *  - Wrapping a HashMap in synchronized (or Collections.synchronizedMap) is correct but makes
 *    every packet lookup grab the same lock -> all workers serialize on it.
 *
 * Writes (add/delete) ARE synchronized here, but for a different reason: they update TWO maps,
 * and two writers racing (e.g. install and delete of the same TEID) could leave the second
 * index pointing at a stale rule. Writes are rare (per session, not per packet), so a lock is
 * cheap there, while reads stay lock-free.
 *
 * PER-PACKET COST: the gNB/DN addresses are resolved ONCE at install time into
 * InetSocketAddress, so the hot path never does a DNS lookup. The UE IP index is keyed by the
 * IPv4 address as an int, so the downlink path just reads 4 bytes and does one map get, no
 * string parsing.
 */
public class RuleTable {

    /** A rule plus everything precomputed for the fast path. Immutable, so safe to share between threads. */
    public record Entry(ForwardingRule rule, int ueIpInt, InetSocketAddress gnbAddress,
                        InetSocketAddress dnAddress, UpfMetrics.SessionCounters counters) {
    }

    private final ConcurrentHashMap<Long, Entry> byUlTeid = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Integer, Entry> byUeIp = new ConcurrentHashMap<>();

    /**
     * Install (or replace) a rule. Validates it and resolves the addresses first, so a bad rule
     * is rejected with a clear message instead of failing later on the packet path.
     */
    public synchronized Entry add(ForwardingRule rule) {
        validate(rule);
        int ueIpInt = ipv4ToInt(rule.ueIp());
        InetSocketAddress gnb = resolve(rule.gnbHost(), rule.gnbPort(), "gnbHost");
        InetSocketAddress dn = resolve(rule.dnHost(), rule.dnPort(), "dnHost");
        Entry entry = new Entry(rule, ueIpInt, gnb, dn, new UpfMetrics.SessionCounters());

        // Replacing an existing TEID: drop the old UE IP index entry if the IP changed.
        Entry old = byUlTeid.put(rule.ulTeid(), entry);
        if (old != null && old.ueIpInt() != ueIpInt) {
            byUeIp.remove(old.ueIpInt(), old); // remove(key, value): only if it still maps to the old entry
        }
        // Same UE IP under a different TEID: the newest session wins; remove the stale uplink entry.
        Entry sameIp = byUeIp.put(ueIpInt, entry);
        if (sameIp != null && sameIp.rule().ulTeid() != rule.ulTeid()) {
            byUlTeid.remove(sameIp.rule().ulTeid(), sameIp);
        }
        return entry;
    }

    /** Delete by uplink TEID. Returns true if a rule existed. */
    public synchronized boolean delete(long ulTeid) {
        Entry old = byUlTeid.remove(ulTeid);
        if (old == null) {
            return false;
        }
        byUeIp.remove(old.ueIpInt(), old);
        return true;
    }

    /** Uplink lookup: lock-free. Returns null if unknown. */
    public Entry byUlTeid(long ulTeid) {
        return byUlTeid.get(ulTeid);
    }

    /** Downlink lookup by the IPv4 address as an int: lock-free. Returns null if unknown. */
    public Entry byUeIp(int ueIpInt) {
        return byUeIp.get(ueIpInt);
    }

    /** Convenience for tests and tools: lookup by dotted-quad string. */
    public Entry byUeIp(String ueIp) {
        return byUeIp(ipv4ToInt(ueIp));
    }

    public int size() {
        return byUlTeid.size();
    }

    /** Weakly consistent view (ConcurrentHashMap iterators never throw ConcurrentModificationException). */
    public Collection<Entry> entries() {
        return byUlTeid.values();
    }

    private static void validate(ForwardingRule r) {
        if (r == null) throw new IllegalArgumentException("rule is missing");
        if (r.ulTeid() <= 0 || r.ulTeid() > GtpuHeader.MAX_TEID) throw new IllegalArgumentException("ulTeid must be 1..2^32-1");
        if (r.dlTeid() <= 0 || r.dlTeid() > GtpuHeader.MAX_TEID) throw new IllegalArgumentException("dlTeid must be 1..2^32-1");
        if (r.ueIp() == null) throw new IllegalArgumentException("ueIp is missing");
        if (r.gnbPort() < 1 || r.gnbPort() > 65535) throw new IllegalArgumentException("gnbPort must be 1..65535");
        if (r.dnPort() < 1 || r.dnPort() > 65535) throw new IllegalArgumentException("dnPort must be 1..65535");
    }

    private static InetSocketAddress resolve(String host, int port, String field) {
        if (host == null || host.isBlank()) throw new IllegalArgumentException(field + " is missing");
        InetSocketAddress a = new InetSocketAddress(host, port); // resolves the name NOW (one DNS lookup per rule)
        if (a.isUnresolved()) throw new IllegalArgumentException(field + " cannot be resolved: " + host);
        return a;
    }

    /**
     * "10.45.0.1" -> 0x0A2D0001. Accepts only an IPv4 literal (four numbers), never a host name,
     * so this never triggers DNS.
     */
    public static int ipv4ToInt(String ip) {
        if (ip == null || !ip.matches("\\d{1,3}(\\.\\d{1,3}){3}")) {
            throw new IllegalArgumentException("ueIp must be an IPv4 address: " + ip);
        }
        try {
            InetAddress a = InetAddress.getByName(ip); // a literal is parsed, not looked up
            if (!(a instanceof Inet4Address)) throw new IllegalArgumentException("not IPv4: " + ip);
            return ByteBuffer.wrap(a.getAddress()).getInt();
        } catch (UnknownHostException e) {
            throw new IllegalArgumentException("ueIp must be an IPv4 address: " + ip);
        }
    }
}
