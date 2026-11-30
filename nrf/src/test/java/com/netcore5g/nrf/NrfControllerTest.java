package com.netcore5g.nrf;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Full Spring context + MockMvc: exercises the real controller, JSON mapping and error handler. */
@SpringBootTest
@AutoConfigureMockMvc
class NrfControllerTest {

    @Autowired
    MockMvc mvc;

    @Test
    void registerHeartbeatDiscoverDeregister() throws Exception {
        String body = "{\"nfType\":\"SMF\",\"host\":\"smf\",\"port\":8083}";
        mvc.perform(put("/nnrf-nfm/v1/nf-instances/smf-1").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.nfInstanceId").value("smf-1"));
        // same PUT again -> 200 (replace), not a duplicate
        mvc.perform(put("/nnrf-nfm/v1/nf-instances/smf-1").contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());

        mvc.perform(patch("/nnrf-nfm/v1/nf-instances/smf-1")).andExpect(status().isNoContent());

        mvc.perform(get("/nnrf-disc/v1/nf-instances").param("target-nf-type", "SMF"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nfInstances", hasSize(1)))
                .andExpect(jsonPath("$.nfInstances[0].host").value("smf"));

        mvc.perform(delete("/nnrf-nfm/v1/nf-instances/smf-1")).andExpect(status().isNoContent());
        mvc.perform(get("/nnrf-disc/v1/nf-instances").param("target-nf-type", "SMF"))
                .andExpect(jsonPath("$.nfInstances", hasSize(0)));
    }

    @Test
    void heartbeatForUnknownNfIs404WithErrorBody() throws Exception {
        mvc.perform(patch("/nnrf-nfm/v1/nf-instances/ghost"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    void invalidRegistrationIs400() throws Exception {
        mvc.perform(put("/nnrf-nfm/v1/nf-instances/x").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nfType\":\"SMF\",\"host\":\"\",\"port\":0}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/nnrf-disc/v1/nf-instances").param("target-nf-type", "BANANA"))
                .andExpect(status().isBadRequest());
    }

    @Test
    void healthEndpointIsUp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(jsonPath("$.status").value("UP"));
    }
}
