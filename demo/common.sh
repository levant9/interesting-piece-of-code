#!/usr/bin/env bash

set -euo pipefail

root=$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")/.." && pwd)
jar="$root/target/payment-decisions-0.0.1-SNAPSHOT.jar"
java=java
if [[ -n "${JAVA_HOME:-}" ]]; then
  java="$JAVA_HOME/bin/java"
fi

payment='{"reference":"ABC-123","amountMinor":4999,"currency":"GBP","merchantId":"SHOP-42"}'
run_number=0
app_pid=
log_dir=

stop_app() {
  if [[ -n "$app_pid" ]]; then
    if kill -0 "$app_pid" 2>/dev/null; then
      kill "$app_pid" 2>/dev/null || true
      for ((i = 0; i < 100; i++)); do
        if ! kill -0 "$app_pid" 2>/dev/null; then
          break
        fi
        sleep 0.1
      done
      if kill -0 "$app_pid" 2>/dev/null; then
        kill -KILL "$app_pid" 2>/dev/null || true
      fi
    fi
    wait "$app_pid" 2>/dev/null || true
    app_pid=
  fi
}

cleanup() {
  stop_app
  if [[ -n "$log_dir" ]]; then
    rm -f -- "$log_dir/application.log"
    rmdir -- "$log_dir"
  fi
}

start_app() {
  local score_latency=$1 fail_score=$2 port readiness
  "$java" -jar "$jar" \
    --server.address=127.0.0.1 \
    --server.port=0 \
    --payment.policy-location=classpath:payment-policy.yaml \
    "--payment.simulation.score-latency=$score_latency" \
    --payment.simulation.merchant-latency=50ms \
    "--payment.simulation.fail-score=$fail_score" \
    --payment.simulation.fail-merchant=false >"$log_dir/application.log" 2>&1 &
  app_pid=$!

  for ((i = 0; i < 300; i++)); do
    port=$(sed -nE 's/.*Tomcat started on port ([0-9]+).*/\1/p' "$log_dir/application.log" | tail -n 1)
    if [[ -n "$port" ]]; then
      base="http://127.0.0.1:$port"
      if readiness=$(curl -fsS --max-time 1 "$base/actuator/health/readiness" 2>/dev/null) &&
        jq -e '.status == "UP"' <<<"$readiness" >/dev/null; then
        return
      fi
    fi
    if ! kill -0 "$app_pid" 2>/dev/null; then
      echo "Application exited during startup:" >&2
      cat "$log_dir/application.log" >&2
      return 1
    fi
    sleep 0.1
  done
  echo "Application did not become ready:" >&2
  cat "$log_dir/application.log" >&2
  return 1
}

evaluate() {
  local label=$1 body=$2 expected_status=$3 expected_reason=$4 key=${5:-}
  local -a headers=(-H 'Content-Type: application/json')
  if [[ -n "$key" ]]; then
    headers+=(-H "Idempotency-Key: $key")
  fi
  response=$(curl -fsS --max-time 5 "${headers[@]}" --data-binary "$body" \
    "$base/payments/evaluate")
  printf '%s: %s\n' "$label" "$(jq -c . <<<"$response")"
  if ! jq -e --arg status "$expected_status" --arg reason "$expected_reason" \
    '.status == $status and .reason == $reason' <<<"$response" >/dev/null; then
    echo "Unexpected decision for $label." >&2
    return 1
  fi
}

show_metrics() {
  local path
  for path in /actuator/health/readiness /actuator/metrics/payment.decision.duration /actuator/metrics/payment.provider.duration; do
    printf '\n%s%s\n' "$base" "$path"
    curl -fsS --max-time 5 "$base$path" | jq .
  done
}

demo_main() {
  local command
  for command in curl jq; do
    if ! command -v "$command" >/dev/null 2>&1; then
      echo "Demo requires $command on PATH. See README.md for setup." >&2
      return 1
    fi
  done
  if [[ ! -f "$jar" ]]; then
    echo "Build the application first with ./mvnw clean verify: $jar" >&2
    return 1
  fi

  log_dir=$(mktemp -d "${TMPDIR:-/tmp}/payment-demo.XXXXXXXX")
  trap cleanup EXIT
  trap 'exit 130' INT
  trap 'exit 143' TERM
  start_app "$1" "$2"
  printf '\nApplication: %s\n' "$base"
  run_demo
  show_metrics

  while true; do
    printf '\nEnter run, metrics, or stop: '
    if ! IFS= read -r command; then
      printf '\nStopping application.\n'
      break
    fi
    case "$command" in
      run) run_demo ;;
      metrics) show_metrics ;;
      stop) break ;;
      *) echo "Unknown command: $command" ;;
    esac
  done
}
