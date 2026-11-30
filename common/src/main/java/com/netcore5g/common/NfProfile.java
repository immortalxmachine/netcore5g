package com.netcore5g.common;

/**
 * What an NF tells the NRF about itself when it registers.
 * A Java record is an immutable data carrier: the compiler generates the
 * constructor, getters (nfInstanceId(), ...), equals/hashCode and toString.
 *
 * @param nfInstanceId unique id of this running instance (a UUID)
 * @param nfType       what kind of NF it is
 * @param host         host name or IP other NFs should use to reach it
 * @param port         port of its main API (for the UPF: the TCP control port)
 */
public record NfProfile(String nfInstanceId, NfType nfType, String host, int port) {

    /** Convenience: base URL for HTTP NFs, e.g. http://smf:8083 */
    public String baseUrl() {
        return "http://" + host + ":" + port;
    }
}
