package com.netcore5g.nrf.api;

import com.netcore5g.common.NfProfile;
import com.netcore5g.common.NfType;
import com.netcore5g.common.NrfClient.DiscoveryResult;
import com.netcore5g.nrf.service.NfRegistry;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

/**
 * HTTP layer of the NRF. Paths follow 3GPP TS 29.510:
 *   nnrf-nfm  = NF Management service (register / heartbeat / deregister)
 *   nnrf-disc = NF Discovery service
 * The controller only translates HTTP <-> service calls; all logic lives in NfRegistry.
 */
@RestController
public class NrfController {

    private final NfRegistry registry;

    public NrfController(NfRegistry registry) { // constructor injection: easy to test, field can be final
        this.registry = registry;
    }

    /** Register (PUT is idempotent: sending the same profile twice gives the same state). */
    @PutMapping("/nnrf-nfm/v1/nf-instances/{nfInstanceId}")
    public ResponseEntity<NfProfile> register(@PathVariable String nfInstanceId, @RequestBody NfProfile body) {
        if (body.nfType() == null || body.host() == null || body.host().isBlank() || body.port() <= 0) {
            throw new IllegalArgumentException("nfType, host and a positive port are required");
        }
        if (body.nfInstanceId() != null && !body.nfInstanceId().equals(nfInstanceId)) {
            throw new IllegalArgumentException("nfInstanceId in body does not match the path");
        }
        // the path is the authority for the id
        NfProfile profile = new NfProfile(nfInstanceId, body.nfType(), body.host(), body.port());
        boolean created = registry.register(profile);
        return ResponseEntity.status(created ? HttpStatus.CREATED : HttpStatus.OK).body(profile);
    }

    /** Heartbeat. 3GPP uses PATCH on the profile with an NF status; we only need "I'm alive". */
    @PatchMapping("/nnrf-nfm/v1/nf-instances/{nfInstanceId}")
    public ResponseEntity<Void> heartbeat(@PathVariable String nfInstanceId) {
        if (!registry.heartbeat(nfInstanceId)) {
            throw new NfNotFoundException(nfInstanceId);
        }
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/nnrf-nfm/v1/nf-instances/{nfInstanceId}")
    public ResponseEntity<Void> deregister(@PathVariable String nfInstanceId) {
        registry.deregister(nfInstanceId); // deleting something already gone is still a success
        return ResponseEntity.noContent().build();
    }

    /** Discovery, e.g. GET /nnrf-disc/v1/nf-instances?target-nf-type=SMF */
    @GetMapping("/nnrf-disc/v1/nf-instances")
    public DiscoveryResult discover(@RequestParam("target-nf-type") NfType targetType) {
        return new DiscoveryResult(registry.discover(targetType));
    }
}
