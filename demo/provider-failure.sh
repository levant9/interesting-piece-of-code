#!/usr/bin/env bash
source "$(dirname -- "${BASH_SOURCE[0]}")/common.sh"

run_demo() {
  evaluate 'Unavailable score provider' "$payment" REVIEW PROVIDER_UNAVAILABLE
}

demo_main 75ms true
