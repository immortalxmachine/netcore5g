"""Scrape the UPF /metrics endpoint and turn it into per-interval KPIs.

The UPF only exposes CUMULATIVE counters (total packets since start, total bytes,
...). A KPI such as "packets per second" is the DIFFERENCE between two scrapes
divided by the time between them. This script:

  1. polls GET <upf>/metrics every --interval seconds for --duration seconds,
  2. fires POST <upf>/fault at scheduled times to create labelled anomalies,
  3. writes one CSV row per interval: t_s, KPIs, label (1 = fault active), fault_type.

All traffic in NetCore5G is SIMULATED (traffic-gen sends synthetic UDP packets).

Example:
  python analytics/scrape.py --upf http://localhost:8084 --interval 1 --duration 120 \
      --faults "drop:0.4@30+8,delay:15@70+6" --out analytics/data/kpis.csv

The pure functions parse_faults, kpis_from_samples and label_for do no network I/O,
so they are unit-tested without a running UPF.
"""

import argparse
import csv
import os
import sys
import time

import requests

# Order of columns in the output CSV.
KPI_COLUMNS = ["pps_in", "pps_out", "drop_rate", "throughput_mbps", "mean_latency_us"]
CSV_COLUMNS = ["t_s"] + KPI_COLUMNS + ["label", "fault_type"]

FAULT_TYPES = ("drop", "delay")


def parse_faults(spec):
    """Parse a fault schedule string into a list of dicts.

    Format: comma-separated items "type:param@start+duration", e.g.
      "drop:0.4@30+8"  -> drop 40% of packets from t=30 s for 8 s
      "delay:15@70+6"  -> add 15 ms delay per packet from t=70 s for 6 s
    Times are seconds since the scrape started. An empty string means no faults.
    Raises ValueError on malformed input.
    """
    schedule = []
    if spec is None or spec.strip() == "":
        return schedule
    for item in spec.split(","):
        item = item.strip()
        try:
            type_part, rest = item.split(":", 1)        # "drop", "0.4@30+8"
            param_part, timing = rest.split("@", 1)     # "0.4", "30+8"
            start_part, dur_part = timing.split("+", 1)  # "30", "8"
            fault = {
                "type": type_part.strip().lower(),
                "param": float(param_part),
                "start_s": float(start_part),
                "duration_s": float(dur_part),
            }
        except ValueError:
            # split() returned too few parts, or float() failed
            raise ValueError(f"bad fault item '{item}', expected type:param@start+duration")

        # Sanity checks so a typo fails loudly instead of silently doing nothing.
        if fault["type"] not in FAULT_TYPES:
            raise ValueError(f"unknown fault type '{fault['type']}' (use drop or delay)")
        if fault["type"] == "drop" and not (0.0 < fault["param"] <= 1.0):
            raise ValueError("drop rate must be in (0, 1]")
        if fault["type"] == "delay" and fault["param"] <= 0:
            raise ValueError("delay ms must be > 0")
        if fault["start_s"] < 0 or fault["duration_s"] <= 0:
            raise ValueError("start must be >= 0 and duration > 0")
        schedule.append(fault)

    # Overlapping windows would make labels ambiguous (which fault caused it?).
    schedule.sort(key=lambda f: f["start_s"])
    for a, b in zip(schedule, schedule[1:]):
        if a["start_s"] + a["duration_s"] > b["start_s"]:
            raise ValueError("fault windows must not overlap")
    return schedule


def kpis_from_samples(prev, cur):
    """Compute per-interval KPIs from two /metrics snapshots (dicts).

    Returns a dict with the KPI_COLUMNS, or None if the interval must be skipped:
      - time did not move forward (dt <= 0), or
      - any counter went DOWN, which means the UPF restarted and its counters
        reset to 0. A negative delta is meaningless, so we drop that interval
        and simply use `cur` as the new baseline for the next one.
    """
    dt = (cur["timestampMs"] - prev["timestampMs"]) / 1000.0  # seconds
    if dt <= 0:
        return None

    # Delta (difference) of every cumulative counter we need.
    d = {}
    for key in ("packetsIn", "packetsOut", "packetsDropped", "bytesOut", "processingNanosTotal"):
        d[key] = cur[key] - prev[key]
        if d[key] < 0:
            return None  # counter reset -> UPF restarted

    d_in = d["packetsIn"]
    return {
        "pps_in": d_in / dt,
        "pps_out": d["packetsOut"] / dt,
        # fraction of incoming packets that were dropped; 0 if nothing arrived
        "drop_rate": d["packetsDropped"] / d_in if d_in > 0 else 0.0,
        # bits per second / 1e6 = megabits per second
        "throughput_mbps": d["bytesOut"] * 8 / dt / 1e6,
        # average processing time per packet, nanoseconds -> microseconds
        "mean_latency_us": d["processingNanosTotal"] / d_in / 1000.0 if d_in > 0 else 0.0,
    }


def label_for(t, schedule):
    """Return (label, fault_type) for the interval that ENDS at time t.

    A row at time t describes the interval (t - interval, t]. We label it 1 if t is
    inside the half-open window (start, start + duration]: the interval ending
    exactly at `start` happened before the fault, the one ending at
    start + duration was still under the fault.
    """
    for fault in schedule:
        if fault["start_s"] < t <= fault["start_s"] + fault["duration_s"]:
            return 1, fault["type"]
    return 0, "none"


def fault_params(fault):
    """Build the query parameters for POST /fault (see docs/CONTRACTS.md)."""
    params = {"type": fault["type"], "durationMs": int(fault["duration_s"] * 1000)}
    if fault["type"] == "drop":
        params["rate"] = fault["param"]
    else:
        params["ms"] = int(fault["param"])
    return params


def fetch_metrics(upf, timeout=2.0):
    """GET <upf>/metrics and return the JSON dict."""
    resp = requests.get(f"{upf}/metrics", timeout=timeout)
    resp.raise_for_status()
    return resp.json()


def fire_fault(upf, params, timeout=2.0):
    """POST <upf>/fault with the given query parameters."""
    resp = requests.post(f"{upf}/fault", params=params, timeout=timeout)
    resp.raise_for_status()
    return resp.json()


def run(upf, interval, duration, schedule, out_path):
    """Main polling loop. Writes the CSV row by row (flushes, so Ctrl+C keeps data)."""
    out_dir = os.path.dirname(out_path)
    if out_dir:
        os.makedirs(out_dir, exist_ok=True)

    fired = set()          # indexes of faults already sent
    prev = None            # previous /metrics snapshot
    rows = 0
    start = time.monotonic()
    next_tick = start

    with open(out_path, "w", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=CSV_COLUMNS)
        writer.writeheader()
        try:
            while True:
                elapsed = time.monotonic() - start
                if elapsed > duration:
                    break

                # 1) Fire any fault whose start time has arrived.
                for i, fault in enumerate(schedule):
                    if i not in fired and elapsed >= fault["start_s"]:
                        try:
                            print(f"[t={elapsed:6.1f}s] fault -> {fire_fault(upf, fault_params(fault))}")
                        except requests.RequestException as e:
                            print(f"[t={elapsed:6.1f}s] WARN fault request failed: {e}", file=sys.stderr)
                        fired.add(i)

                # 2) Scrape the counters.
                try:
                    cur = fetch_metrics(upf)
                except requests.RequestException as e:
                    print(f"[t={elapsed:6.1f}s] WARN scrape failed: {e}", file=sys.stderr)
                    cur = None
                t = round(time.monotonic() - start, 3)

                # 3) Turn two snapshots into one KPI row.
                if prev is not None and cur is not None:
                    kpis = kpis_from_samples(prev, cur)
                    if kpis is None:
                        print(f"[t={t:6.1f}s] counter reset or clock issue, interval skipped")
                    else:
                        label, ftype = label_for(t, schedule)
                        row = {"t_s": t, "label": label, "fault_type": ftype}
                        row.update({k: round(v, 4) for k, v in kpis.items()})
                        writer.writerow(row)
                        f.flush()
                        rows += 1
                prev = cur  # None after a failed scrape -> next interval is skipped too

                # 4) Sleep until the next tick (fixed rate, no drift).
                next_tick += interval
                time.sleep(max(0.0, next_tick - time.monotonic()))
        finally:
            # Never leave a fault running on the UPF after we stop.
            try:
                fire_fault(upf, {"type": "clear"})
            except requests.RequestException:
                pass
    print(f"wrote {rows} rows to {out_path}")
    return rows


def main(argv=None):
    p = argparse.ArgumentParser(description="Scrape UPF /metrics into a labelled KPI CSV (simulated traffic).")
    p.add_argument("--upf", default="http://localhost:8084", help="UPF HTTP base URL")
    p.add_argument("--interval", type=float, default=1.0, help="seconds between scrapes")
    p.add_argument("--duration", type=float, default=120.0, help="total scrape time in seconds")
    p.add_argument("--faults", default="drop:0.4@30+8,delay:15@70+6",
                   help='schedule "type:param@start+duration,...", empty string for none')
    p.add_argument("--out", default="analytics/data/kpis.csv", help="output CSV path")
    args = p.parse_args(argv)

    schedule = parse_faults(args.faults)
    run(args.upf.rstrip("/"), args.interval, args.duration, schedule, args.out)


if __name__ == "__main__":
    main()
