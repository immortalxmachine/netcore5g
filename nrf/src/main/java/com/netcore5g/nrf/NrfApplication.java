package com.netcore5g.nrf;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * NRF = Network Repository Function. In a 5G Service-Based Architecture every NF
 * registers its profile here and discovers its peers here, so nothing needs
 * hard-coded addresses. Think of it as the core network's service registry
 * (the same idea as Eureka or Consul in microservice land).
 */
@SpringBootApplication
public class NrfApplication {
    public static void main(String[] args) {
        SpringApplication.run(NrfApplication.class, args);
    }
}
