package com.netcore5g.amf;

import com.netcore5g.amf.smf.PduSession;
import com.netcore5g.amf.smf.SmfClient;
import com.netcore5g.amf.smf.SmfUnavailableException;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest
@AutoConfigureMockMvc
class AmfControllerTest {

    @Autowired
    MockMvc mvc;

    @MockBean
    SmfClient smf;

    private static String body(String supi) {
        return "{\"supi\":\"" + supi + "\",\"gnbHost\":\"127.0.0.1\",\"gnbPort\":40000}";
    }

    @Test
    void registerThenDeregister() throws Exception {
        when(smf.createSession(eq("imsi-001010000000001"), anyString(), anyInt()))
                .thenReturn(new PduSession("s1", "imsi-001010000000001", "10.45.0.1", 4097, 4098, "upf", 2152));
        mvc.perform(post("/namf/v1/ue/register").contentType(MediaType.APPLICATION_JSON).content(body("imsi-001010000000001")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.state").value("REGISTERED"))
                .andExpect(jsonPath("$.session.ueIp").value("10.45.0.1"));
        mvc.perform(get("/namf/v1/ue/imsi-001010000000001")).andExpect(jsonPath("$.state").value("REGISTERED"));
        mvc.perform(post("/namf/v1/ue/imsi-001010000000001/deregister"))
                .andExpect(jsonPath("$.state").value("DEREGISTERED"));
    }

    @Test
    void smfDownIs503AndBadSupiIs400AndUnknownIs404() throws Exception {
        when(smf.createSession(eq("imsi-001010000000009"), anyString(), anyInt()))
                .thenThrow(new SmfUnavailableException("no SMF", null));
        mvc.perform(post("/namf/v1/ue/register").contentType(MediaType.APPLICATION_JSON).content(body("imsi-001010000000009")))
                .andExpect(status().isServiceUnavailable());
        mvc.perform(post("/namf/v1/ue/register").contentType(MediaType.APPLICATION_JSON).content(body("phone-123")))
                .andExpect(status().isBadRequest());
        mvc.perform(get("/namf/v1/ue/imsi-999999999")).andExpect(status().isNotFound());
    }
}
