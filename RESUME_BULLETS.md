# Resume bullets: NetCore5G

Every number below comes from a real run of this repo (simulated traffic). Sources:
`results/loadtest.json`, `results/sweep/`, `analytics/metrics.json`, `./mvnw verify` + `pytest`.

- Built a simplified 5G core in Java 17/Spring Boot: NRF, AMF and SMF microservices with REST service discovery, heartbeat expiry and a UE state machine.
- Wrote a multithreaded UDP UPF with GTP-U tunnelling and a TCP control channel; it forwarded 150,000/150,000 round trips at 5,000/s, p99 7.0 ms.
- Load-tested to saturation: zero loss up to 10,000 round trips/s (about 20k UPF forwards/s); 115 automated tests including a black-box end-to-end test.
- Detected injected UPF faults with IsolationForest (F1 0.84 vs 0.71 z-score baseline); deployed via Docker Compose and Kubernetes (kind) in GitHub Actions CI.

Word counts: 25, 23, 22, 23.
