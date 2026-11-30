package com.netcore5g.smf;

import com.netcore5g.common.NfProfile;
import com.netcore5g.common.NfType;
import com.netcore5g.common.NrfClient;
import com.netcore5g.smf.service.SessionService;
import com.netcore5g.smf.service.TeidAllocator;
import com.netcore5g.smf.service.UeIpPool;
import com.netcore5g.smf.upf.TcpUpfControlClient;
import com.netcore5g.smf.upf.UpfControl;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.net.InetSocketAddress;
import java.util.Optional;
import java.util.function.Supplier;

/** Builds the SMF's plain-Java collaborators and hands them to Spring. */
@Configuration
public class SmfConfig {

    /** Only created when NRF_URL is set; the SMF still works standalone without it. */
    @Bean(initMethod = "start", destroyMethod = "close")
    @ConditionalOnExpression("!'${smf.nrf-url}'.isEmpty()")
    public NrfClient nrfClient(@Value("${smf.nrf-url}") String nrfUrl,
                               @Value("${smf.advertise-host}") String host,
                               @Value("${server.port}") int port) {
        return new NrfClient(nrfUrl, NfType.SMF, host, port);
    }

    /**
     * Where's the UPF? Ask the NRF first (service discovery); if no UPF is registered
     * or there's no NRF, fall back to the configured UPF_HOST:UPF_CONTROL_PORT.
     */
    @Bean
    public Supplier<InetSocketAddress> upfLocator(Optional<NrfClient> nrf,
                                                  @Value("${smf.upf-host}") String host,
                                                  @Value("${smf.upf-control-port}") int port) {
        return () -> nrf.flatMap(c -> c.discoverOne(NfType.UPF))
                .map((NfProfile p) -> new InetSocketAddress(p.host(), p.port())) // resolves DNS (e.g. "upf")
                .orElseGet(() -> new InetSocketAddress(host, port));
    }

    @Bean(destroyMethod = "close")
    public TcpUpfControlClient upfControl(Supplier<InetSocketAddress> upfLocator) {
        return new TcpUpfControlClient(upfLocator);
    }

    @Bean
    public SessionService sessionService(UpfControl upf,
                                         @Value("${smf.ue-ip-pool}") String pool,
                                         @Value("${smf.upf-n3-port}") int n3Port,
                                         @Value("${smf.dn-host}") String dnHost,
                                         @Value("${smf.dn-port}") int dnPort) {
        return new SessionService(new UeIpPool(pool), new TeidAllocator(), upf, n3Port, dnHost, dnPort);
    }
}
