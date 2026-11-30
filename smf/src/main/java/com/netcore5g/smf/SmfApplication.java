package com.netcore5g.smf;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * SMF = Session Management Function. Sets up the UE's data path:
 * allocates its IP address and tunnel ids, and programs the UPF to forward its packets.
 */
@SpringBootApplication
public class SmfApplication {
    public static void main(String[] args) {
        SpringApplication.run(SmfApplication.class, args);
    }
}
