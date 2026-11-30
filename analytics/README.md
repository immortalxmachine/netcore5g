# analytics/ - KPI scraping and anomaly detection for the UPF

> All traffic in NetCore5G is **simulated** (traffic-gen sends synthetic UDP packets through
> the UPF). Every number in `metrics.json` and the plot comes from a real run of this
> simulator, not from a live operator network.

## What it does

1. **`scrape.py`** polls the UPF's `GET /metrics` endpoint (cumulative counters, see
   `docs/CONTRACTS.md`) once per interval and turns two consecutive snapshots into KPIs:

   | KPI | Formula (per interval, Δ = cur - prev) |
   |---|---|
   | `pps_in` / `pps_out` | ΔpacketsIn / Δt, ΔpacketsOut / Δt |
   | `drop_rate` | ΔpacketsDropped / ΔpacketsIn (0 if no packets) |
   | `throughput_mbps` | ΔbytesOut × 8 / Δt / 1e6 |
   | `mean_latency_us` | ΔprocessingNanosTotal / ΔpacketsIn / 1000 (0 if no packets) |

   If any counter goes down (UPF restarted, counters reset) that interval is skipped.
   While scraping it injects faults with `POST /fault` at scheduled times so the data
   contains known anomalies.

2. **`detect.py`** runs two detectors over the KPI CSV and scores them against the labels:
   - **IsolationForest** (scikit-learn) on standardized KPIs, fitted on the whole run
     without labels (`contamination="auto"`). A `--mode warmup` option fits only on the
     fault-free start of the run ("learn normal"); see the docstring for why it is not the
     default (IsolationForest scores saturate for points far outside the training range).
   - **Rolling z-score baseline**: mean/std of the previous 20 samples (past only), flag if
     |z| > 3 on any KPI.

   It writes precision / recall / F1 (+ tp/fp/fn) to `analytics/metrics.json` and a plot to
   `docs/screenshots/05-anomaly.png`.

## How faults are labelled

`--faults "drop:0.4@30+8,delay:15@70+6"` means: at t = 30 s drop 40% of packets for 8 s,
at t = 70 s add 15 ms per-packet delay for 6 s (t = seconds since the scrape started).

Each CSV row at time `t_s` describes the interval that **ends** at `t_s`. It gets
`label = 1` (and `fault_type = drop|delay`) when `start < t_s <= start + duration`,
otherwise `label = 0`, `fault_type = none`. The labels are used **only for evaluation**,
never for training. Because the fault request and the scrape are not perfectly aligned,
the row right at a window edge can disagree with what the UPF actually did (about one
row per edge).

## Run it

Setup (once, from the repo root):

```bash
python -m venv analytics/.venv
analytics/.venv/Scripts/python -m pip install -r analytics/requirements.txt   # Windows
# Linux/macOS: analytics/.venv/bin/python -m pip install -r analytics/requirements.txt
```

Start the core (NRF, AMF, SMF, UPF) and traffic-gen so traffic flows for **at least as long
as the scrape** (traffic should already be running when the scrape starts), then:

```bash
analytics/.venv/Scripts/python analytics/scrape.py --upf http://localhost:8084 \
    --interval 1 --duration 120 --faults "drop:0.4@30+8,delay:15@70+6" \
    --out analytics/data/kpis.csv

analytics/.venv/Scripts/python analytics/detect.py --csv analytics/data/kpis.csv \
    --metrics-out analytics/metrics.json --plot-out docs/screenshots/05-anomaly.png
```

CSV files under `analytics/data/` are gitignored. `metrics.json` and the PNG are meant to be
committed from a real run.

## Tests

```bash
analytics/.venv/Scripts/python -m pytest analytics/tests -q
```

The tests use small synthetic series only (written to pytest's temporary directory),
covering KPI deltas (zero-packet interval, counter reset), fault-schedule parsing,
label boundaries, both detectors, and the full detect pipeline.
