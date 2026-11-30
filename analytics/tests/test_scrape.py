"""Tests for the pure functions in scrape.py (no UPF needed)."""
import pytest

from scrape import fault_params, kpis_from_samples, label_for, parse_faults


def snap(ts_ms, pin, pout, drop, bout, nanos):
    """Build a fake /metrics snapshot."""
    return {"timestampMs": ts_ms, "packetsIn": pin, "packetsOut": pout,
            "packetsDropped": drop, "bytesIn": pin * 100, "bytesOut": bout,
            "processingNanosTotal": nanos, "activeRules": 1, "sessions": {}}


def test_kpis_normal_interval():
    prev = snap(1000, 0, 0, 0, 0, 0)
    cur = snap(3000, 2000, 1800, 200, 250_000, 4_000_000)  # 2 s later
    k = kpis_from_samples(prev, cur)
    assert k["pps_in"] == pytest.approx(1000)
    assert k["pps_out"] == pytest.approx(900)
    assert k["drop_rate"] == pytest.approx(0.1)
    assert k["throughput_mbps"] == pytest.approx(250_000 * 8 / 2 / 1e6)
    assert k["mean_latency_us"] == pytest.approx(4_000_000 / 2000 / 1000)  # 2 us


def test_kpis_zero_packet_interval_has_no_division_error():
    prev = snap(1000, 500, 500, 0, 5000, 100)
    cur = snap(2000, 500, 500, 0, 5000, 100)  # nothing happened
    k = kpis_from_samples(prev, cur)
    assert k == {"pps_in": 0.0, "pps_out": 0.0, "drop_rate": 0.0,
                 "throughput_mbps": 0.0, "mean_latency_us": 0.0}


def test_kpis_counter_reset_is_skipped():
    prev = snap(5000, 10_000, 9_000, 10, 1_000_000, 50_000)
    cur = snap(6000, 300, 300, 0, 30_000, 900)  # UPF restarted -> counters smaller
    assert kpis_from_samples(prev, cur) is None


def test_kpis_non_increasing_time_is_skipped():
    s = snap(1000, 1, 1, 0, 1, 1)
    assert kpis_from_samples(s, s) is None


def test_parse_faults_default_schedule():
    sched = parse_faults("drop:0.4@30+8,delay:15@70+6")
    assert sched == [
        {"type": "drop", "param": 0.4, "start_s": 30.0, "duration_s": 8.0},
        {"type": "delay", "param": 15.0, "start_s": 70.0, "duration_s": 6.0},
    ]
    assert fault_params(sched[0]) == {"type": "drop", "rate": 0.4, "durationMs": 8000}
    assert fault_params(sched[1]) == {"type": "delay", "ms": 15, "durationMs": 6000}


def test_parse_faults_empty():
    assert parse_faults("") == []


@pytest.mark.parametrize("bad", [
    "drop0.4@30+8",          # missing ':'
    "drop:0.4@30",           # missing '+duration'
    "drop:abc@30+8",         # not a number
    "jitter:5@10+2",         # unknown type
    "drop:1.5@10+2",         # rate > 1
    "delay:-3@10+2",         # negative delay
    "drop:0.4@10+0",         # zero duration
    "drop:0.4@10+10,delay:5@15+3",  # overlapping windows
])
def test_parse_faults_invalid(bad):
    with pytest.raises(ValueError):
        parse_faults(bad)


def test_label_window_boundaries():
    sched = parse_faults("drop:0.4@30+8")
    assert label_for(29.9, sched) == (0, "none")
    assert label_for(30.0, sched) == (0, "none")    # interval ended as the fault started
    assert label_for(30.01, sched) == (1, "drop")
    assert label_for(38.0, sched) == (1, "drop")    # last faulted interval
    assert label_for(38.01, sched) == (0, "none")
