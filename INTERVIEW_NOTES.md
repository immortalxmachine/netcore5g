# NetCore5G: interview notes

Twenty questions an interviewer could ask about this project. Each answer points at the code that backs it.
All traffic in the project is simulated.

---

### 1. Walk me through what happens when a UE registers.
`traffic-gen` (acting as the gNB) calls `POST /namf/v1/ue/register` on the AMF
([`AmfController.register`](amf/src/main/java/com/netcore5g/amf/api/AmfController.java)). In
[`RegistrationService.register`](amf/src/main/java/com/netcore5g/amf/service/RegistrationService.java) the UE moves
`DEREGISTERED → REGISTERING`. The AMF then finds an SMF through the NRF and asks it for a PDU session. The SMF
([`SessionService.create`](smf/src/main/java/com/netcore5g/smf/service/SessionService.java)) allocates an IP and two
TEIDs, then installs a forwarding rule on the UPF over TCP. When that succeeds the AMF moves the UE to `REGISTERED`
and returns the session. If anything fails, the UE goes back to `DEREGISTERED` and the SMF gives the IP back.

### 2. TCP vs UDP: where do you use each and why?
- **TCP** for control: SMF → UPF rule installs ([`TcpUpfControlClient`](smf/src/main/java/com/netcore5g/smf/upf/TcpUpfControlClient.java),
  [`ControlServer`](upf/src/main/java/com/netcore5g/upf/ControlServer.java)) and all HTTP between NFs. A lost or
  out-of-order rule install would be a bug, so I want reliable, ordered delivery.
- **UDP** for user data ([`DataPlane`](upf/src/main/java/com/netcore5g/upf/DataPlane.java)), the same as real GTP-U.

### 3. Why is the user plane UDP and not TCP?
The UE's own traffic is usually already TCP. Carrying TCP inside TCP causes **head-of-line blocking** and two
retransmission loops fighting each other ("TCP meltdown"). The tunnel should just carry packets and let the endpoints
handle reliability. UDP also needs no per-flow connection state in the UPF, adds only an 8-byte header, and a late
voice or video packet is useless anyway. Real 5G does the same: GTP-U runs over UDP port 2152.

### 4. What is GTP-U and what is a TEID?
GTP-U is the tunnelling protocol between the gNB and the UPF. Each user packet is wrapped in a GTP-U header. The
**TEID** (Tunnel Endpoint ID, 32 bits) says which session or tunnel the packet belongs to, so the UPF can find the
right forwarding rule with one hash lookup, without parsing the inner packet. My codec is in
[`GtpuHeader`](upf/src/main/java/com/netcore5g/upf/GtpuHeader.java): flags `0x30` (version 1, PT=1), type `0xFF`
(G-PDU), a 16-bit length and the 32-bit TEID, all written with `ByteBuffer` in big-endian (network) order. The
[`EndToEndTest`](e2e/src/test/java/com/netcore5g/e2e/EndToEndTest.java) builds the header by hand, so a bug that is the
same in my encoder and decoder couldn't cancel itself out and slip past the test.

### 5. TCP is a byte stream. How do you know where one control message ends?
Length-prefix framing: `[4-byte big-endian length][JSON bytes]`. The sender uses `writeInt(len)`. The receiver uses
`readInt()` followed by `readNBytes(len)`, which keeps reading until it has all `len` bytes. Frames over 64 KiB close
the connection (`ControlServer.handle`), because a bogus length could otherwise make us allocate gigabytes. The other
option is a delimiter like `\n`, but then the payload has to escape that character.

### 6. How did you size the UPF thread pool?
Per-packet work is CPU-bound (parse 8 bytes, a hash lookup, a copy, then a non-blocking send), so threads ≈ cores.
Extra threads would only add context switches. For blocking, IO-bound work the rule of thumb is
`cores × (1 + wait/compute)`. The pool is configurable through `UPF_WORKERS`; the benchmark used 4. See the comment at
the top of `DataPlane`.

### 7. What happens when packets arrive faster than the workers can process them?
The pool is a `ThreadPoolExecutor` with a **bounded** `ArrayBlockingQueue`. When it's full, the rejection handler
drops the packet and counts it (tail drop, like a router). `Executors.newFixedThreadPool` uses an *unbounded* queue,
which would let memory and latency grow without limit. The load sweep shows this: 0 % loss up to 10k round trips/s,
then 50.9 % loss at 20k offered, with the backlog pushing p50 to about 714 ms
([`results/sweep/`](results/sweep)).

### 8. Why `ConcurrentHashMap` everywhere?
Tomcat request threads (NRF, SMF, AMF) and UPF worker threads read and write these maps at the same time. A plain
`HashMap` changed concurrently can lose entries, and iterating it while another thread writes can throw
`ConcurrentModificationException`. `Collections.synchronizedMap` would put every packet lookup behind one lock.
`ConcurrentHashMap` gives lock-free reads and fine-grained locking on writes. Uses:
[`NfRegistry`](nrf/src/main/java/com/netcore5g/nrf/service/NfRegistry.java),
[`RuleTable`](upf/src/main/java/com/netcore5g/upf/RuleTable.java),
[`RegistrationService`](amf/src/main/java/com/netcore5g/amf/service/RegistrationService.java).

### 9. Why `AtomicLong` / `LongAdder` for counters? What's the race with `count++`?
`count++` is three steps: read, add, write. If two threads both read 5 and both write 6, one increment is lost. Atomic
classes do the increment with a CPU compare-and-swap, so no lock is needed. `LongAdder` (in
[`UpfMetrics`](upf/src/main/java/com/netcore5g/upf/UpfMetrics.java)) spreads the count over several cells, so many
threads incrementing at once don't all fight over one memory location. `ConcurrencyTest` checks 16 threads × 10,000
increments with nothing lost.

### 10. Where could a deadlock happen, and how did you avoid it?
A deadlock needs two threads each holding one lock and waiting for the other's. In the AMF I lock **per UE**
(`synchronized (ueContext)`) and a thread never holds two UE locks at once, so there's no lock-ordering cycle. The UPF
`RuleTable.add/delete` uses a single lock (so both indexes change together), and nothing is called while holding it
that takes another lock. The SMF's control client is `synchronized`, but it only does socket I/O, with timeouts (2 s
connect, 3 s read), so a dead UPF can't block threads forever.

### 11. Why lock per UE instead of one global lock?
Different UEs register fully in parallel. Duplicate requests for the *same* UE are serialised, so the second one
sees `REGISTERED` and returns the existing session instead of creating another one.
`RegistrationServiceTest.concurrentDuplicateRegistrationsCreateOneSession` fires 50 parallel registrations for one
SUPI and asserts exactly one SMF call.

### 12. How does service discovery work, and what happens when an NF dies?
Each NF `PUT`s its profile to the NRF and `PATCH`es a heartbeat every 5 s
([`NrfClient`](common/src/main/java/com/netcore5g/common/NrfClient.java)). An expiry task on the NRF
([`HeartbeatExpiryTask`](nrf/src/main/java/com/netcore5g/nrf/service/HeartbeatExpiryTask.java), a
`ScheduledExecutorService`) removes NFs that miss 3 heartbeats (15 s). If the NRF restarts and forgets everyone,
heartbeats get a 404 and the NF registers again, so startup order doesn't matter. Consumers look up peers on each call
(`discoverOne`), which picks one instance at random as simple client-side load balancing.

### 13. REST vs gRPC: why does 5G's SBI use REST, and what did you use?
3GPP picked HTTP/2 + JSON REST for the Service-Based Interface (TS 29.500), because it's widely understood,
works with standard tooling, and is easy to extend with optional JSON fields. gRPC (protobuf over HTTP/2) is faster
and strongly typed, but needs shared schemas and is harder to debug. I used HTTP/1.1 + JSON through Spring
`RestClient`. For the hot path (packet forwarding) neither is used: that's raw UDP.

### 14. How does the SMF allocate UE IPs? Why that data structure?
[`UeIpPool`](smf/src/main/java/com/netcore5g/smf/service/UeIpPool.java) uses a `BitSet`, one bit per address
(8 KB for a /16), plus a round-robin cursor. `nextClearBit` skips 64 used addresses at a time. Freeing an address
clears one bit (O(1)). The network and broadcast addresses are reserved. The methods are `synchronized` because
"find a free bit, then set it" is check-then-act, so two threads could otherwise get the same IP. A
`Queue<Integer>` of free IPs would cost about 16+ bytes per address. Tested for exhaustion, reuse after release, and
5,000 concurrent allocations being unique.

### 15. What if the UPF is down when a session is created?
`SessionService.create` catches the failure, **releases the IP it just allocated** (compensation, like a mini saga),
and throws `UpfUnavailableException`. The global handler turns that into **503**, and the AMF rolls the UE back to
`DEREGISTERED`. Tested in `SessionServiceTest.upfFailureReleasesTheIp`.

### 16. Kubernetes Deployment vs Service?
A **Deployment** keeps N pod replicas running and does rolling updates; pods are temporary and get new IPs. A
**Service** gives those pods a stable DNS name (`smf`, `upf`) and virtual IP, and load-balances to whichever pods
match its label selector. The UPF Service mixes TCP (8805) and UDP (2152/2153) ports. The ConfigMap holds shared env
vars. Readiness probes on `/actuator/health` keep traffic away from a pod until Spring has started. See [`k8s/`](k8s).
A real bug I hit: Kubernetes injects `<SERVICE>_PORT=tcp://<ip>:<port>` env vars for every Service, so the SMF pod got
`SMF_PORT=tcp://10.96...` and Spring crashed trying to use it as `server.port`. The fix was `enableServiceLinks: false`
(discovery goes through cluster DNS instead).

### 17. How do you know the whole system works, not just the units?
[`EndToEndTest`](e2e/src/test/java/com/netcore5g/e2e/EndToEndTest.java) launches the four real jars as processes on
free ports and waits for NRF discovery. It registers a UE, sends a hand-built GTP-U packet up to a fake DN socket,
echoes it back down, and checks the downlink TEID. It also checks that unknown TEIDs are dropped and that deregistering
removes the UPF rule. CI also runs a Docker Compose smoke test and a kind cluster with an in-cluster load-test Job.

### 18. Why IsolationForest, and how does it compare to the baseline?
IsolationForest isolates points with random splits; anomalies get isolated in fewer splits. It needs no labels and
handles several KPIs together (drop rate, latency, pps, throughput). I compared it to a rolling z-score
(|z| > 3 on any KPI, past 20 samples). On the real run (119 samples, 2 injected faults,
[`analytics/metrics.json`](analytics/metrics.json)) IsolationForest got **P 0.76 / R 0.93 / F1 0.84** and the z-score
**P 0.71 / R 0.71 / F1 0.71**. The z-score misses later fault seconds because the fault values enter its own rolling
window and inflate the standard deviation. I fit IsolationForest on the whole run (unsupervised) rather than a clean
warm-up. Trained only on a narrow normal range, it gave about the same score to every far-out point, so it couldn't
tell big faults from mildly odd normal samples. That reasoning is in the `detect.py` docstring.

### 19. Explain the latency fault's effect on drops.
15 ms of injected delay per packet with 4 workers means at most 4 / 0.015 ≈ 267 packets/s can be processed, but
4,000/s are arriving. By Little's law the queue grows until the bounded queue overflows and starts dropping. When the
fault clears, the backlog drains in a burst. That's why the drop-rate panel spikes at the *end* of the delay window in
[`05-anomaly.png`](docs/screenshots/05-anomaly.png), and why a couple of detections right after the window are real
after-effects that the labels count as false positives.

### 20. How did you measure latency, and why percentiles instead of the average?
The gNB writes `System.nanoTime()` into each payload. When the packet comes back (gNB → UPF → DN → UPF → gNB), the
same JVM subtracts it, so there's no clock-sync issue
([`GnbEndpoint`](traffic-gen/src/main/java/com/netcore5g/trafficgen/GnbEndpoint.java)). Samples go into a
preallocated `long[]`, which is sorted once at the end
([`Percentiles.nearestRank`](traffic-gen/src/main/java/com/netcore5g/trafficgen/Percentiles.java)). That's exact and
cheap for a few hundred thousand samples; a histogram (HdrHistogram) would be the choice for unbounded runs. The
average hides the tail: at 5,000 pps the p50 is 3.4 ms but the p99 is 7.0 ms, and the p99 is what users feel. The
sender paces by target send time and parks in short batches rather than busy-spinning (`TrafficGen.sendPaced`).
