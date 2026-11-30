package com.netcore5g.nrf.service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/**
 * Background "janitor" that expires dead NFs.
 *
 * Uses a ScheduledExecutorService (rather than Spring's @Scheduled) to show the
 * plain-Java mechanism: one daemon thread runs registry.expireStale() every second.
 * Checking every 1 s means an NF is removed at most ~1 s after it crosses the
 * 15 s limit (3 missed 5 s heartbeats).
 */
public class HeartbeatExpiryTask {

    private final NfRegistry registry;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "nrf-expiry");
        t.setDaemon(true);
        return t;
    });

    public HeartbeatExpiryTask(NfRegistry registry) {
        this.registry = registry;
    }

    @PostConstruct
    public void start() {
        // scheduleWithFixedDelay: the next run starts 1 s after the previous one *finishes*,
        // so runs can never overlap even if one is slow.
        scheduler.scheduleWithFixedDelay(registry::expireStale, 1, 1, TimeUnit.SECONDS);
    }

    @PreDestroy
    public void stop() {
        scheduler.shutdownNow();
    }
}
