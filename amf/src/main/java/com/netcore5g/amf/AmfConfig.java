package com.netcore5g.amf;

import com.netcore5g.amf.service.RegistrationService;
import com.netcore5g.amf.smf.RestSmfClient;
import com.netcore5g.amf.smf.SmfClient;
import com.netcore5g.common.NfType;
import com.netcore5g.common.NrfClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.util.Optional;

@Configuration
public class AmfConfig {

    /** Created only when NRF_URL is set. */
    @Bean(initMethod = "start", destroyMethod = "close")
    @ConditionalOnExpression("!'${amf.nrf-url}'.isEmpty()")
    public NrfClient nrfClient(@Value("${amf.nrf-url}") String nrfUrl,
                               @Value("${amf.advertise-host}") String host,
                               @Value("${server.port}") int port) {
        return new NrfClient(nrfUrl, NfType.AMF, host, port);
    }

    @Bean
    public SmfClient smfClient(Optional<NrfClient> nrf, @Value("${amf.smf-url}") String smfUrl) {
        return new RestSmfClient(nrf, smfUrl);
    }

    @Bean
    public RegistrationService registrationService(SmfClient smf) {
        return new RegistrationService(smf);
    }
}
