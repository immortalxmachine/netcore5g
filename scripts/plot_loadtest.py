"""Plot the load-test sweep (results/sweep/rate-*.json) -> docs/screenshots/04-loadtest.png.

Two separate panels instead of one dual-axis chart, because throughput (pps) and latency (ms)
have different units:
  left : achieved vs offered packet rate (a perfect system sits on the dashed y = x line)
  right: round-trip latency percentiles vs offered rate (log scale: values span 1 ms .. 1 s)
All numbers come from real traffic-gen runs of this repo; the traffic itself is simulated.

Run:  analytics/.venv/Scripts/python scripts/plot_loadtest.py
"""
import glob
import json
import os

import matplotlib

matplotlib.use("Agg")  # no GUI needed, render straight to PNG
import matplotlib.pyplot as plt

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SURFACE, INK, MUTED, GRID = "#fcfcfb", "#0b0b0b", "#52514e", "#e4e3df"
SERIES = {"p50": "#2a78d6", "p95": "#eb6834", "p99": "#1baf7a"}  # validated first three categorical slots


def load_runs():
    runs = [json.load(open(p)) for p in glob.glob(os.path.join(ROOT, "results", "sweep", "rate-*.json"))]
    return sorted(runs, key=lambda r: r["ratePps"])


def main():
    runs = load_runs()
    offered = [r["ratePps"] for r in runs]
    achieved = [r["throughputPps"] for r in runs]

    plt.rcParams.update({"font.size": 10, "text.color": INK, "axes.labelcolor": MUTED,
                         "xtick.color": MUTED, "ytick.color": MUTED, "axes.edgecolor": GRID})
    fig, (ax1, ax2) = plt.subplots(1, 2, figsize=(11, 4.4), facecolor=SURFACE)
    for ax in (ax1, ax2):
        ax.set_facecolor(SURFACE)
        ax.grid(True, color=GRID, linewidth=0.8)
        ax.spines[["top", "right"]].set_visible(False)
        ax.set_xscale("log")
        ax.set_xticks(offered, [f"{o:,}" for o in offered])
        ax.minorticks_off()
        ax.set_xlabel("offered load (round trips / s, 50 UEs, 200 B)")

    # left: throughput
    top = max(offered) * 1.15
    ax1.plot([offered[0], top], [offered[0], top], linestyle="--", color=MUTED, linewidth=1, label="ideal (y = x)")
    ax1.plot(offered, achieved, color=SERIES["p50"], linewidth=2, marker="o", markersize=8,
             markeredgecolor=SURFACE, markeredgewidth=2, label="achieved")
    ax1.set_yscale("log")
    ax1.set_yticks(offered, [f"{o:,}" for o in offered])
    ax1.minorticks_off()
    ax1.set_ylabel("received round trips / s")
    ax1.set_title("Throughput", loc="left", fontweight="bold")
    for r in runs:
        if r["lossPct"] > 0:
            ax1.annotate(f'{r["lossPct"]:.1f}% loss', (r["ratePps"], r["throughputPps"]),
                         textcoords="offset points", xytext=(-30, -24), color=INK)
    ax1.legend(frameon=False, loc="upper left")

    # right: latency percentiles
    for key, color in SERIES.items():
        ys = [r["latencyMs"][key] for r in runs]
        ax2.plot(offered, ys, color=color, linewidth=2, marker="o", markersize=8,
                 markeredgecolor=SURFACE, markeredgewidth=2, label=key)
    ax2.set_yscale("log")
    ax2.set_yticks([1, 10, 100, 1000], ["1", "10", "100", "1,000"])
    ax2.minorticks_off()
    ax2.set_ylabel("gNB > UPF > DN > UPF > gNB, ms (log scale)")
    ax2.set_title("Round-trip latency through the UPF", loc="left", fontweight="bold")
    ax2.legend(frameon=False, loc="upper left")

    workers = runs[0].get("upfWorkers")
    fig.suptitle(f"NetCore5G load-test sweep: simulated traffic, UPF with {workers} worker threads, "
                 "all processes on one laptop", x=0.01, ha="left", color=MUTED, fontsize=9)
    fig.tight_layout(rect=(0, 0, 1, 0.95))
    out = os.path.join(ROOT, "docs", "screenshots", "04-loadtest.png")
    os.makedirs(os.path.dirname(out), exist_ok=True)
    fig.savefig(out, dpi=130, facecolor=SURFACE)
    print("wrote", out, os.path.getsize(out) // 1024, "KB")


if __name__ == "__main__":
    main()
