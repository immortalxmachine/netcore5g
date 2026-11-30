package com.netcore5g.amf.smf;

import com.netcore5g.common.NfProfile;
import com.netcore5g.common.NfType;
import com.netcore5g.common.NrfClient;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.util.Map;
import java.util.Optional;

/**
 * Calls the SMF over REST (the 5G Service-Based Interface, SBI, is HTTP/2 + JSON
 * in real networks; we use HTTP/1.1 + JSON).
 *
 * The SMF's address comes from the NRF on every call (so a restarted or scaled SMF is
 * picked up automatically), falling back to a configured URL.
 */
public class RestSmfClient implements SmfClient {

    private final Optional<NrfClient> nrf;
    private final String fallbackUrl;
    private final RestClient http;

    public RestSmfClient(Optional<NrfClient> nrf, String fallbackUrl) {
        this.nrf = nrf;
        this.fallbackUrl = fallbackUrl;
        SimpleClientHttpRequestFactory f = new SimpleClientHttpRequestFactory();
        f.setConnectTimeout(2000); // fail fast instead of hanging the UE's registration
        f.setReadTimeout(5000);
        this.http = RestClient.builder().requestFactory(f).build();
    }

    String smfBaseUrl() {
        return nrf.flatMap(c -> c.discoverOne(NfType.SMF)).map(NfProfile::baseUrl).orElse(fallbackUrl);
    }

    @Override
    public PduSession createSession(String supi, String gnbHost, int gnbPort) {
        String url = smfBaseUrl() + "/nsmf-pdusession/v1/sm-contexts";
        try {
            PduSession s = http.post().uri(url)
                    .body(Map.of("supi", supi, "gnbHost", gnbHost, "gnbPort", gnbPort))
                    .retrieve().body(PduSession.class);
            if (s == null) throw new SmfUnavailableException("empty response from SMF", null);
            return s;
        } catch (RestClientException e) {
            throw new SmfUnavailableException("SMF call failed (" + url + "): " + e.getMessage(), e);
        }
    }

    @Override
    public void releaseSession(String sessionId) {
        try {
            http.delete().uri(smfBaseUrl() + "/nsmf-pdusession/v1/sm-contexts/{id}", sessionId)
                    .retrieve().toBodilessEntity();
        } catch (RestClientException e) {
            throw new SmfUnavailableException("SMF release failed: " + e.getMessage(), e);
        }
    }
}
