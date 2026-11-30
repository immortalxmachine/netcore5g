package com.netcore5g.smf.api;

import com.netcore5g.smf.service.PduSession;
import com.netcore5g.smf.service.SessionService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.util.Collection;

/** HTTP layer of the SMF (3GPP TS 29.502 "Nsmf_PDUSession" style paths). */
@RestController
@RequestMapping("/nsmf-pdusession/v1/sm-contexts")
public class SmfController {

    /** Request DTO with Bean Validation: bad input becomes a 400 before reaching the service. */
    public record CreateSmContextRequest(@NotBlank String supi,
                                         @NotBlank String gnbHost,
                                         @Min(1) @Max(65535) int gnbPort) {
    }

    private final SessionService sessions;

    public SmfController(SessionService sessions) {
        this.sessions = sessions;
    }

    @PostMapping
    public ResponseEntity<PduSession> create(@Valid @RequestBody CreateSmContextRequest req) {
        PduSession s = sessions.create(req.supi(), req.gnbHost(), req.gnbPort());
        return ResponseEntity.status(HttpStatus.CREATED).body(s);
    }

    @GetMapping
    public Collection<PduSession> list() {
        return sessions.all();
    }

    @GetMapping("/{sessionId}")
    public PduSession get(@PathVariable String sessionId) {
        return sessions.get(sessionId).orElseThrow(() -> new SessionNotFoundException(sessionId));
    }

    @DeleteMapping("/{sessionId}")
    public ResponseEntity<Void> release(@PathVariable String sessionId) {
        if (!sessions.release(sessionId)) throw new SessionNotFoundException(sessionId);
        return ResponseEntity.noContent().build();
    }
}
