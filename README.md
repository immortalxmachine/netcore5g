# NetCore5G

![demo](docs/screenshots/demo.gif)

A simplified **5G core network-function simulator**. The NRF, AMF and SMF are Spring Boot REST microservices. The
**UPF** is a multithreaded plain-Java UDP data plane that uses a real-format GTP-U tunnel header. It also includes a
UDP load generator, a KPI anomaly detector (IsolationForest), Docker Compose and Kubernetes manifests, and CI.

> **All traffic and KPI data here is SIMULATED.** There is no radio, no real UE and no real gNB. `traffic-gen` plays
> the gNB and the data network, and faults are injected on purpose through the UPF's `/fault` endpoint. Every number
> in this README comes from real runs of this repository's code. The raw outputs are in [`results/`](results) and
> [`analytics/metrics.json`](analytics/metrics.json).

## Results (real runs, Windows laptop, all processes on one machine)

| What | Result | Source |
|---|---|---|
| Automated tests | **115 passing**: 93 JUnit 5 (incl. 1 black-box end-to-end test that launches the 4 NF jars) + 22 pytest | `./mvnw verify`, `pytest analytics/tests` |
| Headline load test | 50 UEs registered via AMF, 5,000 round trips/s for 30 s: **150,000 / 150,000 received, 0 % loss**, RTT **p50 3.4 ms, p95 5.6 ms, p99 7.0 ms** | [`results/loadtest.json`](results/loadtest.json) |
| Capacity sweep | **0 % loss up to 10,000 round trips/s** (about 20k UPF forwards/s, p99 33.8 ms). At 20,000 offered it saturates: **50.9 % loss**, p50 714 ms | [`results/sweep/`](results/sweep) |
| Kubernetes (kind, in CI) | 4 NF pods `Running`; in-cluster load-test Job: **10,000 / 10,000 received at 1,000/s, 0 % loss** | CI job `kind-deploy`, screenshot 6 |
| Anomaly detection | 119 one-second KPI samples, 2 injected fault windows. **IsolationForest P 0.76 / R 0.93 / F1 0.84** vs rolling z-score **P 0.71 / R 0.71 / F1 0.71** | [`analytics/metrics.json`](analytics/metrics.json) |

A "round trip" is gNB → UPF (GTP-U decap) → DN → UPF (GTP-U encap) → gNB, so the UPF forwards two packets per
round trip. The UPF ran with `UPF_WORKERS=4`. The sweep started with a 10 s warm-up run (JIT compilation) whose
result was thrown away; see [`scripts/loadtest-sweep.sh`](scripts/loadtest-sweep.sh).

## Screenshots

| | |
|---|---|
| ![](docs/screenshots/01-compose-up.png) **1. Core up:** every NF is healthy and registered with the NRF. Started as `java -jar` processes with `scripts/local-core.sh`; the Compose stack is exercised in CI. | ![](docs/screenshots/02-ue-registration.png) **2. UE registration:** the AMF registers the UE, the SMF allocates IP `10.45.0.1` and TEIDs, and the UPF installs the rule over TCP. |
| ![](docs/screenshots/03-upf-metrics.png) **3. Live UPF `/metrics`** during the 5,000 pps test (headless Chrome capture): counters plus per-session bytes for 50 UEs. | ![](docs/screenshots/04-loadtest.png) **4. Load-test sweep**, plotted by `scripts/plot_loadtest.py` from `results/sweep/*.json`. |
| ![](docs/screenshots/05-anomaly.png) **5. KPI time series**: shaded areas are the injected faults; markers are detections. Plotted by `analytics/detect.py`. | ![](docs/screenshots/06-kubectl-pods.png) **6. `kubectl`** on a kind cluster in GitHub Actions: NF pods Running, the in-cluster load-test Job, Services (UPF mixes TCP + UDP ports). |
| ![](docs/screenshots/07-ci-green.png) **7. CI green** ([run](https://github.com/immortalxmachine/netcore5g/actions/runs/46439173184)): build + tests, pytest, Compose smoke test, kind deploy. | |

Screenshots 1, 2, 6 (from the CI job log) and the GIF are real command output, rendered to images by [`scripts/termshot.py`](scripts/termshot.py)
(the GIF replays a recorded session with idle waits shortened to 1.5 s).

## Architecture

```mermaid
flowchart LR
    subgraph CP["Control plane (Spring Boot, REST/JSON)"]
        NRF["NRF :8081<br/>registry + discovery<br/>heartbeat expiry"]
        AMF["AMF :8082<br/>UE state machine"]
        SMF["SMF :8083<br/>PDU sessions, IP pool, TEIDs"]
    end
    subgraph UP["User plane (plain Java)"]
        UPF["UPF<br/>N3 UDP :2152 / N6 UDP :2153<br/>control TCP :8805 / HTTP :8084<br/>thread pool + rule table"]
    end
    TG["traffic-gen<br/>(simulated gNB + DN)"]
    AN["analytics/<br/>scrape + IsolationForest"]

    AMF -- register / heartbeat --> NRF
    SMF -- register / heartbeat --> NRF
    UPF -- register / heartbeat --> NRF
    AMF -- discover SMF --> NRF
    SMF -- discover UPF --> NRF
    TG -- "POST /namf/v1/ue/register" --> AMF
    AMF -- "POST /nsmf-pdusession/v1/sm-contexts" --> SMF
    SMF -- "TCP: length-prefixed JSON INSTALL/DELETE" --> UPF
    TG <-- "UDP: GTP-U (uplink / downlink)" --> UPF
    UPF <-- "UDP: plain packets (N6)" --> TG
    AN -- "GET /metrics, POST /fault" --> UPF
```

### Sequence: UE registration → PDU session → rule install → data forwarding

```mermaid
sequenceDiagram
    participant G as gNB (traffic-gen)
    participant A as AMF
    participant N as NRF
    participant S as SMF
    participant U as UPF
    participant D as DN (traffic-gen)

    G->>A: POST /namf/v1/ue/register {supi, gnbHost, gnbPort}
    Note over A: DEREGISTERED → REGISTERING
    A->>N: GET /nnrf-disc/v1/nf-instances?target-nf-type=SMF
    N-->>A: [smf:8083]
    A->>S: POST /nsmf-pdusession/v1/sm-contexts
    Note over S: allocate UE IP (BitSet pool) + UL/DL TEIDs
    S->>U: TCP [len][{"op":"INSTALL","rule":{...}}]
    U-->>S: [len][{"ok":true}]
    S-->>A: 201 {sessionId, ueIp, ulTeid, dlTeid, upfHost, upfN3Port}
    Note over A: REGISTERING → REGISTERED
    A-->>G: 200 {state: REGISTERED, session}
    G->>U: UDP :2152 GTP-U(ulTeid) + inner packet
    Note over U: decode header, look up TEID, strip
    U->>D: UDP inner packet
    D->>U: UDP :2153 inner packet (first 4 bytes = UE IP)
    Note over U: look up UE IP, add GTP-U(dlTeid)
    U->>G: UDP GTP-U(dlTeid) + inner packet
```

All interfaces (ports, JSON bodies, the TCP framing and the GTP-U layout) are specified in
[`docs/CONTRACTS.md`](docs/CONTRACTS.md).

## Modules

| Path | What it is | Key ideas |
|---|---|---|
| [`common/`](common) | `NfProfile` record, `NrfClient` | REST client, heartbeat on a `ScheduledExecutorService`, re-register on 404 |
| [`nrf/`](nrf) | Network Repository Function | `ConcurrentHashMap` registry, expiry after 3 missed 5 s heartbeats |
| [`amf/`](amf) | Access & Mobility Function | enum state machine, per-UE locking, SMF discovered via the NRF |
| [`smf/`](smf) | Session Management Function | `BitSet` UE-IP pool, `AtomicLong` TEIDs, TCP control client with compensation on failure |
| [`upf/`](upf) | User Plane Function (no Spring) | `ByteBuffer` GTP-U codec, `DatagramSocket` N3/N6, bounded `ThreadPoolExecutor`, `ServerSocket` control channel, `LongAdder` metrics, fault injection |
| [`traffic-gen/`](traffic-gen) | Load generator (gNB + DN) | paced UDP sender, RTT percentiles |
| [`e2e/`](e2e) | Black-box end-to-end test | launches the real jars, hand-built GTP-U packets |
| [`analytics/`](analytics) | Python KPI analytics | per-second KPIs, labelled fault injection, IsolationForest vs z-score |
| [`k8s/`](k8s) | Kubernetes manifests | Deployment + Service per NF, ConfigMap, load-test Job |

Every Spring NF exposes `/actuator/health` and uses a layered controller → service design with a
`@RestControllerAdvice` global exception handler (400 / 404 / 409 / 503 with a uniform `ApiError` body).

## How to run

Requires Java 17+. Maven comes from the wrapper.

```bash
./mvnw -B verify                 # build + all 93 JUnit tests (incl. end-to-end)
```

### Option A: Docker Compose (one command)

```bash
./mvnw -B package -DskipTests
docker compose up --build -d --wait          # NRF, UPF, SMF, AMF with health checks
docker compose --profile load run --rm --use-aliases traffic-gen   # 50 UEs, 5000 pps, 30 s -> results/loadtest.json
curl -s localhost:8084/metrics
docker compose down
```

### Option B: no Docker (plain `java -jar`)

```bash
./mvnw -B package -DskipTests
scripts/local-core.sh start                  # starts the 4 NFs, waits for health, prints the NRF registry
curl -s -X POST localhost:8082/namf/v1/ue/register -H 'Content-Type: application/json' \
     -d '{"supi":"imsi-001010000000001","gnbHost":"127.0.0.1","gnbPort":40000}'
java -jar traffic-gen/target/traffic-gen.jar --mode amf --ues 50 --rate 5000 --duration 30
scripts/loadtest-sweep.sh                    # the sweep behind the results table
scripts/local-core.sh stop
```

### Option C: Kubernetes on a local kind cluster

```bash
./mvnw -B package -DskipTests
for m in nrf amf smf upf traffic-gen; do docker build -t netcore5g/$m:latest ./$m; done
kind create cluster --name netcore5g
for m in nrf amf smf upf traffic-gen; do kind load docker-image netcore5g/$m:latest --name netcore5g; done
kubectl apply -f k8s/
kubectl -n netcore5g get pods
kubectl apply -f k8s/jobs/traffic-gen-job.yaml      # in-cluster load test (20 UEs, 1000 pps, 10 s)
kubectl -n netcore5g logs job/traffic-gen
```

Exactly these steps run on every push in [the CI workflow](.github/workflows/ci.yml) (`kind-deploy` job); screenshot 6
comes from that job's log.

### Analytics

```bash
python -m venv analytics/.venv && analytics/.venv/Scripts/pip install -r analytics/requirements.txt  # bin/ on Linux
# with the core running and traffic flowing (e.g. traffic-gen --rate 2000 --duration 160):
analytics/.venv/Scripts/python analytics/scrape.py --upf http://localhost:8084 --duration 120 \
    --faults "drop:0.4@30+8,delay:15@70+6" --out analytics/data/kpis.csv
analytics/.venv/Scripts/python analytics/detect.py --csv analytics/data/kpis.csv \
    --metrics-out analytics/metrics.json --plot-out docs/screenshots/05-anomaly.png
```

The delay fault shows a real queueing effect. A 15 ms delay per packet on 4 workers caps the UPF at about
270 packets/s, so the bounded queue fills and starts dropping. When the fault clears, the backlog drains in a burst.
Some detections just after the shaded window are therefore real after-effects, but they count as false positives.

## Configuration

See [`.env.example`](.env.example) for every variable (ports, `NRF_URL`, `UPF_WORKERS`, `UE_IP_POOL`, `DN_HOST`, ...).
No secrets are needed.

## Simplifications vs real 5G (on purpose)

- No authentication (AUSF/UDM), NAS security or real radio. A SUPI is simply trusted.
- The SBI uses HTTP/1.1 + JSON instead of HTTP/2. The SMF → UPF interface is a small TCP/JSON protocol instead of PFCP.
- The SMF allocates both TEIDs (in real 5G the gNB picks the downlink TEID).
- The "inner packet" is a 4-byte UE IP + sequence + timestamp, not a full IPv4 header.

More on the design decisions: [`INTERVIEW_NOTES.md`](INTERVIEW_NOTES.md).
