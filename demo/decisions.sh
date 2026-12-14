#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"

run_demo() {
  local metric before after original
  run_number=$((run_number + 1))
  metric='/actuator/metrics/payment.provider.duration?tag=provider%3Ascore&tag=outcome%3Asuccess'

  evaluate 'First request' "$payment" APPROVE CHECKS_PASSED "demo-$run_number"
  original=$(jq -Sc . <<<"$response")
  before=$(curl -fsS --max-time 5 "$base$metric" | jq -c '[.measurements[] | select(.statistic == "COUNT")][0].value')
  evaluate 'Same-key retry' "$payment" APPROVE CHECKS_PASSED "demo-$run_number"
  after=$(curl -fsS --max-time 5 "$base$metric" | jq -c '[.measurements[] | select(.statistic == "COUNT")][0].value')
  if [[ "$original" != "$(jq -Sc . <<<"$response")" ]] ||
    ! jq -en --argjson before "$before" --argjson after "$after" \
      '$before >= 1 and $after == $before' >/dev/null; then
    echo "The retry did not replay the decision without a provider call." >&2
    return 1
  fi
  printf 'Score provider calls unchanged after replay: %s\n' "$after"
  evaluate 'Low score' "$(jq -c '.reference = "OTHER-123"' <<<"$payment")" DECLINE VERIFICATION_SCORE_TOO_LOW
  evaluate 'Blocked merchant' "$(jq -c '.merchantId = "BLOCKED-42"' <<<"$payment")" DECLINE MERCHANT_BLOCKED
  evaluate 'Amount limit' "$(jq -c '.amountMinor = 10001' <<<"$payment")" DECLINE AMOUNT_LIMIT_EXCEEDED
}

demo_main 75ms false
