package com.netcore5g.amf;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * AMF = Access and Mobility Function: the UE's entry point into the core.
 * Handles registration and, once registered, asks the SMF to set up a data session.
 */
@SpringBootApplication
public class AmfApplication {
    public static void main(String[] args) {
        SpringApplication.run(AmfApplication.class, args);
    }
}
