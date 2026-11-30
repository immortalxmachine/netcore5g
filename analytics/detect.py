"""Detect anomalies in the UPF KPI CSV and score them against the injected faults.

Two detectors are compared on the SAME samples:

  * IsolationForest (scikit-learn) on standardized KPI features. Two modes:

    --mode unsupervised (DEFAULT): fit on every sample of the run. IsolationForest
      is an unsupervised algorithm: anomalies are "few and different", so random
      splits isolate them in fewer steps than normal points. No labels are needed.
      contamination="auto" uses the threshold from the original paper instead of
      telling the model how many faults to expect (that would leak the answer).

    --mode warmup ("learn normal", semi-supervised novelty detection): fit only on
      the first --warmup fraction of samples, which the default fault schedule keeps
      fault-free (checked; if the warm-up contains a fault we fall back to
      unsupervised). Appealing in theory - train on a known-good period, alert on
      deviations - but IsolationForest extrapolates badly: a point FAR outside the
      training range lands in the same leaf as the most extreme training point, so
      its score saturates at "slightly unusual", and with only ~20 training points
      the normal-noise threshold is shaky. In a synthetic smoke test this mode either
      missed most faults (contamination=0.02) or raised many false alarms ("auto"),
      which is why it is not the default.

    Either way, labels are used ONLY for evaluation.

  * Baseline: rolling z-score. For each sample, mean and std of the previous
    --window samples (past only, so no peeking into the future), and the sample is
    flagged if |z| > --threshold on ANY KPI.

Metrics (precision / recall / F1) are computed against the `label` column written
by scrape.py. All traffic is SIMULATED; numbers mean "on this simulated run".

Example:
  python analytics/detect.py --csv analytics/data/kpis.csv \
      --metrics-out analytics/metrics.json --plot-out docs/screenshots/05-anomaly.png
"""

import argparse
import json
import os
from datetime import datetime, timezone

import matplotlib
matplotlib.use("Agg")  # no GUI window; render straight to a PNG file
import matplotlib.pyplot as plt
import numpy as np
import pandas as pd
from sklearn.ensemble import IsolationForest
from sklearn.metrics import confusion_matrix, f1_score, precision_score, recall_score
from sklearn.preprocessing import StandardScaler

FEATURES = ["pps_in", "pps_out", "drop_rate", "throughput_mbps", "mean_latency_us"]


def load_kpis(path):
    """Read the scrape.py CSV and check it has the columns we need."""
    df = pd.read_csv(path)
    missing = [c for c in FEATURES + ["t_s", "label"] if c not in df.columns]
    if missing:
        raise ValueError(f"{path} is missing columns: {missing}")
    return df.sort_values("t_s").reset_index(drop=True)


def zscore_flags(df, features=FEATURES, window=20, threshold=3.0):
    """Rolling z-score baseline. Returns a boolean numpy array (True = anomaly).

    .shift(1) makes the window end at the PREVIOUS sample, so the current value is
    compared to history only. A full window of history is required, so the first
    `window` samples are never flagged (too little history to trust the std).
    """
    flags = np.zeros(len(df), dtype=bool)
    for col in features:
        x = df[col].astype(float)
        mean = x.rolling(window).mean().shift(1)
        std = x.rolling(window).std().shift(1)
        diff = (x - mean).abs()
        # Normal case: z = |x - mean| / std.
        z = diff / std.where(std > 0)
        # A perfectly flat history (std == 0, e.g. drop_rate always 0) has no spread:
        # any change at all is unusual, so treat it as infinitely far away.
        z = z.where(~(std == 0), np.where(diff > 0, np.inf, 0.0))
        flags |= (z > threshold).fillna(False).to_numpy()
    return flags


def isolation_forest_flags(X, contamination="auto", random_state=42, fit_rows=None):
    """Standardize, fit IsolationForest on the first `fit_rows` rows (all if None),
    then predict every row. Returns a boolean numpy array (True = anomaly).

    StandardScaler puts every KPI on the same scale (mean 0, std 1). IsolationForest
    itself picks split points uniformly between a feature's min and max, so it is
    not very sensitive to scale, but standardizing keeps the features comparable and
    is the usual habit. `contamination` sets the decision threshold: a float is the
    fraction of training points treated as outliers, "auto" is the paper's default.
    """
    X = np.asarray(X, dtype=float)
    train = X if fit_rows is None else X[:fit_rows]
    scaler = StandardScaler().fit(train)
    model = IsolationForest(n_estimators=200, contamination=contamination,
                            random_state=random_state)
    model.fit(scaler.transform(train))
    return model.predict(scaler.transform(X)) == -1  # sklearn: -1 outlier, 1 inlier


def evaluate(y_true, y_pred):
    """Precision / recall / F1 plus the raw confusion counts."""
    tn, fp, fn, tp = confusion_matrix(y_true, y_pred, labels=[0, 1]).ravel()
    return {
        "precision": round(float(precision_score(y_true, y_pred, zero_division=0)), 4),
        "recall": round(float(recall_score(y_true, y_pred, zero_division=0)), 4),
        "f1": round(float(f1_score(y_true, y_pred, zero_division=0)), 4),
        "tp": int(tp), "fp": int(fp), "fn": int(fn), "tn": int(tn),
    }


def fault_windows(df):
    """List of (first_index, last_index) for each contiguous run of label == 1."""
    windows, start = [], None
    labels = df["label"].to_numpy()
    for i, lab in enumerate(labels):
        if lab == 1 and start is None:
            start = i
        if lab != 1 and start is not None:
            windows.append((start, i - 1))
            start = None
    if start is not None:
        windows.append((start, len(labels) - 1))
    return windows


def plot(df, if_flags, z_flags, path):
    """Three stacked KPI panels with fault windows shaded and detections marked."""
    os.makedirs(os.path.dirname(path) or ".", exist_ok=True)
    t = df["t_s"].to_numpy()
    step = float(np.median(np.diff(t))) if len(t) > 1 else 1.0  # sampling interval
    panels = [("pps_in", "packets/s in"), ("drop_rate", "drop rate"),
              ("mean_latency_us", "mean latency (us)")]

    fig, axes = plt.subplots(len(panels), 1, figsize=(10, 7), sharex=True)
    for ax, (col, ylabel) in zip(axes, panels):
        y = df[col].to_numpy()
        ax.plot(t, y, color="#1f4e79", linewidth=1.2, label="KPI value")
        # A row at t covers (t - step, t], so shade from the start of the first row.
        for k, (a, b) in enumerate(fault_windows(df)):
            ax.axvspan(t[a] - step, t[b], color="#d62728", alpha=0.15,
                       label="injected fault" if k == 0 else None)
        ax.scatter(t[if_flags], y[if_flags], marker="x", color="#d62728", s=40,
                   zorder=3, label="IsolationForest")
        ax.scatter(t[z_flags], y[z_flags], marker="o", facecolors="none",
                   edgecolors="#ff7f0e", s=60, zorder=3, label="rolling z-score")
        ax.set_ylabel(ylabel)
        ax.grid(alpha=0.3)
    axes[-1].set_xlabel("time since scrape start (s)")
    fig.suptitle("NetCore5G UPF KPI anomaly detection (simulated traffic)")
    # One shared legend at the bottom so it never hides the data.
    handles, labels = axes[0].get_legend_handles_labels()
    fig.legend(handles, labels, loc="lower center", ncol=4, fontsize=9)
    fig.tight_layout(rect=(0, 0.05, 1, 1))  # leave room for the legend
    fig.savefig(path, dpi=100)  # ~1000x700 px, comfortably under 1 MB
    plt.close(fig)


def run(csv_path, metrics_out=None, plot_out=None, mode="unsupervised", warmup=0.2,
        contamination="auto", window=20, threshold=3.0, random_state=42):
    """Full pipeline: load -> detect -> evaluate -> write JSON / PNG. Returns the metrics dict."""
    df = load_kpis(csv_path)
    y = df["label"].astype(int).to_numpy()
    X = df[FEATURES].to_numpy(dtype=float)
    n = len(df)

    warmup_n = int(n * warmup)
    fit_rows = None  # None = fit on all samples
    if mode == "warmup":
        # "Learn normal" needs a clean, big-enough warm-up (labels used only to CHECK this).
        if warmup_n >= 10 and y[:warmup_n].sum() == 0:
            fit_rows = warmup_n
        else:
            print("warm-up contains faults or is too short -> unsupervised fit on all samples")
            mode = "unsupervised_fallback"
    if_flags = isolation_forest_flags(X, contamination, random_state, fit_rows)

    z_flags = zscore_flags(df, FEATURES, window, threshold)

    metrics = {
        "generated_at": datetime.now(timezone.utc).isoformat(timespec="seconds"),
        "note": "simulated traffic (NetCore5G traffic-gen); faults injected via UPF /fault",
        "csv": csv_path.replace("\\", "/"),
        "n_samples": n,
        "run_seconds": round(float(df["t_s"].max()), 1),
        "n_fault_windows": len(fault_windows(df)),
        "n_fault_samples": int(y.sum()),
        "params": {
            "features": FEATURES,
            "isolation_forest": {"mode": mode,
                                 "fit_samples": n if fit_rows is None else fit_rows,
                                 "warmup_fraction": warmup if fit_rows is not None else None,
                                 "contamination": contamination,
                                 "n_estimators": 200, "random_state": random_state},
            "zscore": {"window": window, "threshold": threshold, "past_only": True},
        },
        # Both models are scored on ALL samples (warm-up included) for a fair comparison.
        "isolation_forest": evaluate(y, if_flags),
        "zscore": evaluate(y, z_flags),
    }

    if metrics_out:
        os.makedirs(os.path.dirname(metrics_out) or ".", exist_ok=True)
        with open(metrics_out, "w") as f:
            json.dump(metrics, f, indent=2)
    if plot_out:
        plot(df, if_flags, z_flags, plot_out)
    return metrics


def main(argv=None):
    p = argparse.ArgumentParser(description="IsolationForest vs rolling z-score on UPF KPIs.")
    p.add_argument("--csv", default="analytics/data/kpis.csv")
    p.add_argument("--metrics-out", default="analytics/metrics.json")
    p.add_argument("--plot-out", default="docs/screenshots/05-anomaly.png")
    p.add_argument("--mode", choices=["unsupervised", "warmup"], default="unsupervised",
                   help="fit IsolationForest on all samples, or only on the warm-up")
    p.add_argument("--warmup", type=float, default=0.2, help="warm-up fraction (only for --mode warmup)")
    p.add_argument("--contamination", default="auto",
                   help='IsolationForest contamination: "auto" or a fraction like 0.1')
    p.add_argument("--window", type=int, default=20, help="z-score rolling window (past samples)")
    p.add_argument("--threshold", type=float, default=3.0, help="|z| above this is an anomaly")
    p.add_argument("--random-state", type=int, default=42)
    args = p.parse_args(argv)

    contamination = args.contamination if args.contamination == "auto" else float(args.contamination)
    m = run(args.csv, args.metrics_out, args.plot_out, args.mode, args.warmup, contamination,
            args.window, args.threshold, args.random_state)
    for name in ("isolation_forest", "zscore"):
        r = m[name]
        print(f"{name:17s} precision={r['precision']:.3f} recall={r['recall']:.3f} "
              f"f1={r['f1']:.3f} (tp={r['tp']} fp={r['fp']} fn={r['fn']})")


if __name__ == "__main__":
    main()
