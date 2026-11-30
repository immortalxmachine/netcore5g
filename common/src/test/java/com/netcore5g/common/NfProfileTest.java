package com.netcore5g.common;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class NfProfileTest {

    @Test
    void baseUrlUsesHostAndPort() {
        assertEquals("http://smf:8083", new NfProfile("id", NfType.SMF, "smf", 8083).baseUrl());
    }

    @Test
    void jsonRoundTripMatchesContract() throws Exception {
        ObjectMapper om = new ObjectMapper();
        NfProfile p = new NfProfile("abc", NfType.UPF, "upf", 8805);
        String json = om.writeValueAsString(p);
        // field names must match docs/CONTRACTS.md because the plain-Java UPF builds this JSON too
        assertEquals("{\"nfInstanceId\":\"abc\",\"nfType\":\"UPF\",\"host\":\"upf\",\"port\":8805}", json);
        assertEquals(p, om.readValue(json, NfProfile.class));
    }
}
