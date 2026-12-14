#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"

run_demo() {
  evaluate 'Slow score provider' "$payment" REVIEW EVALUATION_TIMED_OUT
}

demo_main 2s false
