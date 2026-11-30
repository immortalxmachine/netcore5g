"""Tests for detect.py on small SYNTHETIC data (written to pytest's tmp_path only)."""
import json

import numpy as np
import pandas as pd

import detect


def synthetic_df(n=120, faults=((60, 68),), seed=0):
    """Noisy but stable KPIs; inside each (start, end] window drop_rate and latency jump."""
    rng = np.random.default_rng(seed)
    t = np.arange(1, n + 1, dtype=float)
    df = pd.DataFrame({
        "t_s": t,
        "pps_in": 1000 + rng.normal(0, 10, n),
        "pps_out": 1000 + rng.normal(0, 10, n),
        "drop_rate": np.abs(rng.normal(0, 0.002, n)),
        "throughput_mbps": 8 + rng.normal(0, 0.1, n),
        "mean_latency_us": 20 + rng.normal(0, 1, n),
        "label": 0,
        "fault_type": "none",
    })
    for start, end in faults:
        m = (df.t_s > start) & (df.t_s <= end)
        df.loc[m, "drop_rate"] = 0.4
        df.loc[m, "pps_out"] *= 0.6
        df.loc[m, "label"] = 1
        df.loc[m, "fault_type"] = "drop"
    return df


def flat_noise_df(n=120, seed=1):
    """Bounded uniform noise (+-1%) around a constant: never reaches 3 std."""
    rng = np.random.default_rng(seed)
    df = pd.DataFrame({"t_s": np.arange(1, n + 1, dtype=float), "label": 0})
    for col, level in zip(detect.FEATURES, [1000, 1000, 0.01, 8, 20]):
        df[col] = level * (1 + rng.uniform(-0.01, 0.01, n))
    return df


def test_zscore_flags_spike_only():
    df = flat_noise_df()
    df.loc[80, "mean_latency_us"] = 500  # one obvious spike
    flags = detect.zscore_flags(df)
    assert flags[80]
    assert flags.sum() == 1  # only the spike


def test_zscore_flat_noise_flags_nothing():
    assert detect.zscore_flags(flat_noise_df()).sum() == 0


def test_isolation_forest_flags_injected_outlier():
    df = synthetic_df(n=200, faults=())
    X = df[detect.FEATURES].to_numpy()
    X[150] = [200, 50, 0.9, 1.0, 900]  # far away from everything normal
    flags = detect.isolation_forest_flags(X, contamination="auto")
    assert flags[150]


def test_isolation_forest_warmup_fit_flags_injected_outlier():
    df = synthetic_df(n=200, faults=())
    X = df[detect.FEATURES].to_numpy()
    X[150] = [200, 50, 0.9, 1.0, 900]
    flags = detect.isolation_forest_flags(X, contamination=0.02, fit_rows=50)
    assert flags[150]


def test_pipeline_metrics_on_tiny_csv(tmp_path):
    csv_path = tmp_path / "kpis.csv"
    synthetic_df(faults=((40, 48), (80, 86))).to_csv(csv_path, index=False)
    m = detect.run(str(csv_path), str(tmp_path / "m.json"), str(tmp_path / "p.png"))

    saved = json.loads((tmp_path / "m.json").read_text())
    assert saved["n_samples"] == 120
    assert saved["n_fault_windows"] == 2
    assert saved["n_fault_samples"] == 14
    assert saved["params"]["isolation_forest"]["mode"] == "unsupervised"
    for name in ("isolation_forest", "zscore"):
        r = saved[name]
        assert set(r) >= {"precision", "recall", "f1", "tp", "fp", "fn"}
        assert r["tp"] + r["fn"] == 14
        assert 0.0 <= r["f1"] <= 1.0
    assert m["isolation_forest"]["recall"] == 1.0  # a 0.4 drop rate is unmissable
    assert (tmp_path / "p.png").stat().st_size < 1_000_000


def test_pipeline_falls_back_when_warmup_has_faults(tmp_path):
    csv_path = tmp_path / "kpis.csv"
    synthetic_df(faults=((5, 10),)).to_csv(csv_path, index=False)
    m = detect.run(str(csv_path), mode="warmup")
    assert m["params"]["isolation_forest"]["mode"] == "unsupervised_fallback"


def test_pipeline_warmup_mode_uses_clean_warmup(tmp_path):
    csv_path = tmp_path / "kpis.csv"
    synthetic_df(faults=((60, 68),)).to_csv(csv_path, index=False)
    m = detect.run(str(csv_path), mode="warmup", warmup=0.25)
    assert m["params"]["isolation_forest"]["mode"] == "warmup"
    assert m["params"]["isolation_forest"]["fit_samples"] == 30
