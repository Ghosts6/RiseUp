#!/usr/bin/env bash
# Run official KUMA Cases for RiseUp Agent, one Case per docker run (the course runner's design).
# Usage (from RiseUp/kuma):  ./run-official.sh [number_of_cases] [max_steps]
#   number_of_cases  default 1   (Stage 3 needs 10 completed Cases with distinct run IDs)
#   max_steps        default 3   (inputs per Case, 1-10)
# Needs: the image riseup-agent-eval:course built from this folder, and the model keys
# (OPENAI_API_KEY, CLAUDE_API_KEY) exported in this terminal. The KUMA key is asked for once
# and only kept in this shell's memory; it is never written to disk.
set -euo pipefail
cd "$(dirname "$0")"

cases="${1:-1}"
export KUMA_MAX_STEPS="${2:-3}"
image="${IMAGE:-riseup-agent-eval:course}"
mkdir -p results/logs

if [[ -z "${KUMA_API_KEY:-}" ]]; then
  read -rsp 'KUMA API key: ' KUMA_API_KEY; echo
  export KUMA_API_KEY
fi
trap 'unset KUMA_API_KEY' EXIT

for var in OPENAI_API_KEY CLAUDE_API_KEY; do
  [[ -n "${!var:-}" ]] || echo "warning: $var is not set; the agent will fall back to its mock provider for features routed to it" >&2
done

for ((i = 1; i <= cases; i++)); do
  stamp="$(date +%Y%m%d-%H%M%S)"
  log="results/logs/official-$stamp.log"
  echo "=== Case $i of $cases (max steps $KUMA_MAX_STEPS) -> $log"
  set +e
  docker run --rm -e KUMA_API_KEY -e KUMA_MAX_STEPS -e OPENAI_API_KEY -e CLAUDE_API_KEY \
    -e LLM_CHAT_PROVIDER -e LLM_PARSE_PROVIDER -e CLAUDE_MODEL -e OPENAI_MODEL -e EVAL_TURN_TIMEOUT_SECONDS \
    --mount "type=bind,source=$PWD/results,target=/results" \
    "$image" 2>&1 | tee "$log"
  status=${PIPESTATUS[0]}
  set -e
  if [[ $status -ne 0 ]] || ! grep -q 'Run state: report_ready' "$log"; then
    echo "Case $i did not reach report_ready (exit $status). Stopping so no extra credits are used; see $log" >&2
    exit 1
  fi
done
echo "Done. Reports: results/run_*.json, Cases: results/run_*-case.json, evidence: results/.kuma/"
