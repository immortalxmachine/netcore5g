package com.netcore5g.smf;

import com.netcore5g.smf.upf.TcpUpfControlClient;
import com.netcore5g.smf.upf.UpfUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/** Spring context with the UPF client replaced by a Mockito mock. No NRF_URL -> no NrfClient bean. */
@SpringBootTest(properties = "smf.ue-ip-pool=10.45.0.0/30")
@AutoConfigureMockMvc
// fresh context (and fresh IP pool) per test so test order doesn't matter
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_EACH_TEST_METHOD)
class SmfControllerTest {

    @Autowired
    MockMvc mvc;

    @MockBean
    TcpUpfControlClient upf;

    private static final String BODY = "{\"supi\":\"imsi-001010000000001\",\"gnbHost\":\"127.0.0.1\",\"gnbPort\":40000}";

    @Test
    void createGetDeleteSession() throws Exception {
        when(upf.upfHost()).thenReturn("upf");
        String json = mvc.perform(post("/nsmf-pdusession/v1/sm-contexts").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ueIp").value("10.45.0.1"))
                .andExpect(jsonPath("$.upfN3Port").value(2152))
                .andReturn().getResponse().getContentAsString();
        String id = com.jayway.jsonpath.JsonPath.read(json, "$.sessionId");

        mvc.perform(get("/nsmf-pdusession/v1/sm-contexts/" + id)).andExpect(status().isOk());
        mvc.perform(delete("/nsmf-pdusession/v1/sm-contexts/" + id)).andExpect(status().isNoContent());
        mvc.perform(delete("/nsmf-pdusession/v1/sm-contexts/" + id)).andExpect(status().isNotFound());
    }

    @Test
    void poolExhaustionIs503() throws Exception {
        // /30 has 2 usable addresses; the 3rd request must fail cleanly
        for (int i = 0; i < 2; i++) {
            mvc.perform(post("/nsmf-pdusession/v1/sm-contexts").contentType(MediaType.APPLICATION_JSON).content(BODY));
        }
        mvc.perform(post("/nsmf-pdusession/v1/sm-contexts").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.detail").value("UE IP pool exhausted"));
    }

    @Test
    void upfDownIs503AndInvalidBodyIs400() throws Exception {
        doThrow(new UpfUnavailableException("UPF control channel unavailable", null)).when(upf).install(any());
        mvc.perform(post("/nsmf-pdusession/v1/sm-contexts").contentType(MediaType.APPLICATION_JSON).content(BODY))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(post("/nsmf-pdusession/v1/sm-contexts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"supi\":\"\",\"gnbHost\":\"x\",\"gnbPort\":0}"))
                .andExpect(status().isBadRequest());
    }
}
