#!/usr/bin/env bash
# Runs official KUMA Cases one at a time until N have reached report_ready.
# Retries only when the hosted service fails BEFORE a Case is generated (busy / service error),
# which uses no credits; any failure after generation stops the loop so no credits are wasted.
# Usage (from RiseUp/kuma, with KUMA_API_KEY and model keys exported): ./run-with-retry.sh 9 5
set -uo pipefail
cd "$(dirname "$0")"
target="${1:-1}"
steps="${2:-3}"
wait_seconds="${RETRY_WAIT_SECONDS:-600}"
max_attempts="${MAX_ATTEMPTS:-12}"

done_count=0
attempt=0
while (( done_count < target && attempt < max_attempts )); do
  attempt=$((attempt + 1))
  before=$(ls results/logs/official-*.log 2>/dev/null | wc -l)
  ./run-official.sh 1 "$steps" > /dev/null 2>&1
  log=$(ls -t results/logs/official-*.log | head -1)
  if grep -q 'Run state: report_ready' "$log"; then
    done_count=$((done_count + 1))
    echo "$(date '+%H:%M') case $done_count/$target ready: $(grep -o 'Report: run_[a-f0-9]*' "$log") $(grep -E '^Status:' "$log")"
    attempt=0
  elif grep -q '^Group:' "$log"; then
    echo "$(date '+%H:%M') a generated Case failed after generation; stopping. See $log"
    exit 1
  elif grep -qE 'ServiceBusyError|ServiceError|Service is busy|could not process the request' "$log"; then
    echo "$(date '+%H:%M') service unavailable before generation (attempt $attempt/$max_attempts); waiting ${wait_seconds}s"
    sleep "$wait_seconds"
  else
    echo "$(date '+%H:%M') unexpected failure; stopping. See $log"
    exit 1
  fi
done
echo "finished: $done_count/$target Cases ready"
