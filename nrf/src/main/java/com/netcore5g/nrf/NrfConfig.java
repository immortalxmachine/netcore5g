package com.netcore5g.nrf;

import com.netcore5g.nrf.service.HeartbeatExpiryTask;
import com.netcore5g.nrf.service.NfRegistry;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the plain-Java registry classes into Spring as singleton beans. */
@Configuration
public class NrfConfig {

    @Bean
    public NfRegistry nfRegistry(@Value("${nrf.heartbeat-interval-seconds}") long intervalS,
                                 @Value("${nrf.max-missed-heartbeats}") long maxMissed) {
        // 5 s interval * 3 missed = 15 s without a heartbeat -> expired
        return new NfRegistry(System::currentTimeMillis, intervalS * maxMissed * 1000);
    }

    @Bean
    public HeartbeatExpiryTask heartbeatExpiryTask(NfRegistry registry) {
        return new HeartbeatExpiryTask(registry);
    }
}
