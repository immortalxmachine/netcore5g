#!/usr/bin/env bash
# Load-test sweep against a running core (scripts/local-core.sh start). Simulated traffic only.
# 1 warm-up run (JIT compilation; result discarded), then one run per offered rate.
# Writes results/sweep/rate-<pps>.json and the headline run results/loadtest.json (5000 pps, 30 s).
set -euo pipefail
cd "$(dirname "$0")/.."
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
TG=(-jar traffic-gen/target/traffic-gen.jar --mode amf --ues "${UES:-50}" --upf-workers-label "${UPF_WORKERS:-4}")
mkdir -p results/sweep
echo "warm-up (discarded)"; "$JAVA" "${TG[@]}" --rate 2000 --duration 10 --out results/sweep/warmup.tmp.json > /dev/null
rm -f results/sweep/warmup.tmp.json
for rate in ${RATES:-1000 2500 5000 10000 20000}; do
  echo "rate $rate pps"
  "$JAVA" "${TG[@]}" --rate "$rate" --duration 20 --out "results/sweep/rate-$rate.json" | grep -E "loss|throughput|RTT"
  sleep 2
done
echo "headline run: 5000 pps x 30 s"
"$JAVA" "${TG[@]}" --rate 5000 --duration 30 --out results/loadtest.json | tail -14
