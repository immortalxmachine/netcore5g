# NetCore5G interface contracts

This file is the single source of truth for how the modules talk to each other.
Change it in the same commit as any code that changes an interface.

> All traffic and KPI data in this project is **simulated**. No real UE, gNB or radio is involved.

## Ports (defaults; override with env vars)

| NF | Port | Proto | Env var | Purpose |
|----|------|-------|---------|---------|
| NRF | 8081 | HTTP | `NRF_PORT` | registration / discovery |
| AMF | 8082 | HTTP | `AMF_PORT` | UE registration API |
| SMF | 8083 | HTTP | `SMF_PORT` | PDU session API |
| UPF | 8084 | HTTP | `UPF_HTTP_PORT` | `/metrics`, `/actuator/health`, `/fault` |
| UPF | 8805 | TCP  | `UPF_CONTROL_PORT` | rule install/delete from SMF (8805 = real PFCP port) |
| UPF | 2152 | UDP  | `UPF_N3_PORT` | GTP-U from gNB (2152 = real GTP-U port) |
| UPF | 2153 | UDP  | `UPF_N6_PORT` | plain packets from the data network (DN) |

Other env vars: `NRF_URL` (e.g. `http://localhost:8081`), `NF_HOST` (host name this NF advertises to the NRF),
`UPF_WORKERS` (packet thread-pool size), `DN_HOST` / `DN_PORT` (where the UPF forwards uplink, set per rule by SMF),
`UE_IP_POOL` (CIDR, default `10.45.0.0/16`).

## NRF (Spring Boot) — 3GPP-style paths, simplified bodies

`NfProfile` JSON: `{"nfInstanceId":"uuid","nfType":"AMF|SMF|UPF|NRF","host":"smf","port":8083}`

| Method | Path | Result |
|---|---|---|
| PUT | `/nnrf-nfm/v1/nf-instances/{nfInstanceId}` | body NfProfile → 201 (new) / 200 (replace) |
| PATCH | `/nnrf-nfm/v1/nf-instances/{nfInstanceId}` | heartbeat → 204; 404 if unknown (NF must re-register) |
| DELETE | `/nnrf-nfm/v1/nf-instances/{nfInstanceId}` | 204 |
| GET | `/nnrf-disc/v1/nf-instances?target-nf-type=SMF` | 200 `{"nfInstances":[NfProfile...]}` |

Heartbeat every 5 s. NRF expires an NF after 3 missed heartbeats (15 s without PATCH).
For UPF, `port` in its profile is the **control** port (8805).

## SMF (Spring Boot)

`POST /nsmf-pdusession/v1/sm-contexts` body `{"supi":"imsi-001010000000001","gnbHost":"127.0.0.1","gnbPort":40000}`
→ 201 `PduSession`:
```json
{"sessionId":"uuid","supi":"imsi-...","ueIp":"10.45.0.1","ulTeid":4097,"dlTeid":8193,
 "upfHost":"upf","upfN3Port":2152}
```
`DELETE /nsmf-pdusession/v1/sm-contexts/{sessionId}` → 204 (frees IP, deletes UPF rule).
Errors: 503 when the IP pool is exhausted or the UPF is unreachable.

## AMF (Spring Boot)

`POST /namf/v1/ue/register` body `{"supi":"imsi-...","gnbHost":"127.0.0.1","gnbPort":40000}`
→ 200 `{"supi":"...","state":"REGISTERED","session":PduSession}`.
`POST /namf/v1/ue/{supi}/deregister` → 200 `{"supi":"...","state":"DEREGISTERED"}`.
`GET /namf/v1/ue/{supi}` → current UE context.
UE state machine: `DEREGISTERED -> REGISTERING -> REGISTERED`, failure from REGISTERING returns to DEREGISTERED.

## SMF → UPF control protocol (TCP, port 8805)

Each frame = **4-byte big-endian unsigned length N** followed by **N bytes of UTF-8 JSON**.
One request frame gets exactly one response frame. Connection may be reused for many requests.
Max frame 64 KiB (larger → UPF closes the connection).

Requests:
```json
{"op":"INSTALL","rule":{"sessionId":"uuid","ulTeid":4097,"dlTeid":8193,"ueIp":"10.45.0.1",
  "gnbHost":"127.0.0.1","gnbPort":40000,"dnHost":"127.0.0.1","dnPort":9000}}
{"op":"DELETE","ulTeid":4097}
{"op":"PING"}
```
Response: `{"ok":true,"msg":"installed"}` or `{"ok":false,"msg":"reason"}`.

## User plane packet formats (UDP)

GTP-U header (real GTPv1-U mandatory 8-byte header, no optional fields):

| Byte | Field | Value |
|---|---|---|
| 0 | flags: version(3b)=1, PT(1b)=1, rest 0 | `0x30` |
| 1 | message type | `0xFF` (G-PDU) |
| 2-3 | length of payload after the 8-byte header (uint16, big-endian) | |
| 4-7 | TEID (uint32, big-endian) | |

Inner payload (stands in for an IP packet): `[4B UE IPv4][8B seq][8B sendNanoTime][padding...]`.

- **Uplink**: gNB → UPF:2152 `GTP-U(ulTeid) + inner`. UPF decodes, looks up `ulTeid`, strips the header and
  sends `inner` to `dnHost:dnPort`. Unknown TEID or bad header → dropped (counted).
- **Downlink**: DN → UPF:2153 `inner` (first 4 bytes = UE IP). UPF looks up by UE IP, prepends
  `GTP-U(dlTeid)` and sends to `gnbHost:gnbPort`. Unknown UE IP → dropped.

The traffic generator plays both gNB and DN (echo) so it can measure round-trip latency with one clock.

## UPF HTTP (port 8084, plain `com.sun.net.httpserver`)

`GET /actuator/health` → `{"status":"UP"}`

`GET /metrics` → JSON (cumulative counters since start):
```json
{"timestampMs":0,"packetsIn":0,"packetsOut":0,"packetsDropped":0,"bytesIn":0,"bytesOut":0,
 "processingNanosTotal":0,"activeRules":0,
 "sessions":{"4097":{"ueIp":"10.45.0.1","ulPackets":0,"ulBytes":0,"dlPackets":0,"dlBytes":0}}}
```
Mean per-packet processing latency over an interval = Δ`processingNanosTotal` / Δ`packetsIn`.

`POST /fault?type=drop&rate=0.5&durationMs=5000`: drop that fraction of packets for the duration.
`POST /fault?type=delay&ms=20&durationMs=5000`: add that delay to each packet for the duration.
`POST /fault?type=clear`. Response `{"ok":true,"fault":"..."}`. Used only by `analytics/` to create labelled anomalies.

## Results files

- `results/loadtest.json`: written by traffic-gen (ues, ratePps, durationS, sent, received, lossPct,
  throughputPps, throughputMbps, latencyMs {p50,p95,p99}, upfWorkers).
- `analytics/metrics.json`: precision/recall/F1 for IsolationForest and z-score baseline.
