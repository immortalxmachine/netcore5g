package com.netcore5g.amf.api;

import com.netcore5g.amf.service.RegistrationService;
import com.netcore5g.amf.service.UeContext.UeView;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import org.springframework.web.bind.annotation.*;

/** HTTP layer of the AMF (simulator API, loosely 3GPP "Namf" style). */
@RestController
@RequestMapping("/namf/v1/ue")
public class AmfController {

    /** SUPI must look like imsi-<5 to 15 digits>. */
    public record RegisterRequest(@NotBlank @Pattern(regexp = "imsi-\\d{5,15}") String supi,
                                  @NotBlank String gnbHost,
                                  @Min(1) @Max(65535) int gnbPort) {
    }

    private final RegistrationService registrations;

    public AmfController(RegistrationService registrations) {
        this.registrations = registrations;
    }

    @PostMapping("/register")
    public UeView register(@Valid @RequestBody RegisterRequest req) {
        return registrations.register(req.supi(), req.gnbHost(), req.gnbPort());
    }

    @PostMapping("/{supi}/deregister")
    public UeView deregister(@PathVariable String supi) {
        return registrations.deregister(supi);
    }

    @GetMapping("/{supi}")
    public UeView get(@PathVariable String supi) {
        return registrations.find(supi).view();
    }
}
