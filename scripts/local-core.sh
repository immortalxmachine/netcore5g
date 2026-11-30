#!/usr/bin/env bash
# Start / stop / inspect the whole simulated core WITHOUT Docker: four `java -jar` processes.
#   ./mvnw -B package -DskipTests      (once)
#   scripts/local-core.sh start | status | stop
# Logs go to logs/<nf>.log, PIDs to logs/<nf>.pid. All traffic is simulated.
set -euo pipefail
cd "$(dirname "$0")/.."
mkdir -p logs
JAVA="${JAVA_HOME:+$JAVA_HOME/bin/}java"
export NRF_URL=http://127.0.0.1:8081 NF_HOST=127.0.0.1
export DN_HOST="${DN_HOST:-127.0.0.1}" DN_PORT="${DN_PORT:-9000}" UPF_WORKERS="${UPF_WORKERS:-4}"

health() { curl -fsS -m 2 "http://127.0.0.1:$1/actuator/health" 2>/dev/null | grep -q '"UP"'; }

wait_up() { # name port
  for _ in $(seq 1 120); do health "$2" && return 0; sleep 0.5; done
  echo "$1 did not become healthy, see logs/$1.log" >&2; exit 1
}

start_nf() { # name port
  "$JAVA" -Xmx384m -jar "$1/target/$1.jar" > "logs/$1.log" 2>&1 &
  echo $! > "logs/$1.pid"
  wait_up "$1" "$2"
}

case "${1:-status}" in
  start)
    start_nf nrf 8081      # registry first, everyone else registers with it
    start_nf upf 8084
    start_nf smf 8083
    start_nf amf 8082
    sleep 1                # let the first NRF heartbeat tick run
    "$0" status ;;
  status)
    printf '%-5s %-6s %s\n' NF PORT HEALTH
    for nf in nrf:8081 amf:8082 smf:8083 upf:8084; do
      n=${nf%%:*}; p=${nf##*:}
      if health "$p"; then s=UP; else s=DOWN; fi
      printf '%-5s %-6s %s\n' "$n" "$p" "$s"
    done
    echo
    echo "NRF registry (GET /nnrf-disc/v1/nf-instances):"
    for t in AMF SMF UPF; do
      printf '  %-4s ' "$t"
      curl -fsS -m 2 "http://127.0.0.1:8081/nnrf-disc/v1/nf-instances?target-nf-type=$t" \
        | grep -o '"host":"[^"]*","port":[0-9]*' | head -1 || echo "(none)"
    done ;;
  stop)
    for nf in amf smf upf nrf; do
      [ -f "logs/$nf.pid" ] && kill "$(cat "logs/$nf.pid")" 2>/dev/null || true
      rm -f "logs/$nf.pid"
    done
    echo stopped ;;
  *) echo "usage: $0 start|status|stop" >&2; exit 2 ;;
esac
