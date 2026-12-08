#!/usr/bin/env bash
# Replays the inputs of an official KUMA Case through the local preflight (no KUMA credits) and prints,
# per step, the agent's answer and which spans were recorded. Used for Section 7 before/after checks.
# Usage (from RiseUp/kuma, model keys exported): ./replay_case.sh <case.json> [label]
set -euo pipefail
cd "$(dirname "$0")"
case_json="$1"
label="${2:-replay}"
PREFLIGHT_INPUTS="$(python3 -c "import json,sys; c=json.load(open(sys.argv[1])); print(json.dumps([s['prompt'] for s in c['case']['steps']]))" "$case_json")"
export PREFLIGHT_INPUTS
docker run --rm -e PREFLIGHT_INPUTS -e OPENAI_API_KEY -e CLAUDE_API_KEY -e CLAUDE_MODEL -e OPENAI_MODEL \
  --mount "type=bind,source=$PWD/results,target=/results" riseup-agent-eval:course python preflight.py 2>&1 \
  | grep -E 'Preflight|Traceback' || true
run=$(ls -t results/.kuma/runs | head -1)
python3 - "$case_json" "results/.kuma/runs/$run/submissions" "$label" "$run" <<'EOF'
import json, sys
from pathlib import Path
case = json.load(open(sys.argv[1]))["case"]
subs = sorted(Path(sys.argv[2]).glob("step-*.json"))
print(f"## {sys.argv[3]}: {case['title']} (local run {sys.argv[4]})")
for step, sub in zip(case["steps"], subs):
    d = json.loads(sub.read_text())
    spans = [s["name"] for s in d["extensions"]["trace_evidence"]["spans"]]
    tools = [s for s in d["extensions"]["trace_evidence"]["spans"] if s["name"].startswith("execute_tool")]
    print(f"\n### {step['step_id']}\nUSER: {step['prompt'].splitlines()[0]}")
    print(f"SPANS: {spans}")
    for t in tools:
        print("TOOL args:", json.dumps(t["attributes"].get("gen_ai.tool.call.arguments")))
    print("AGENT:", d["output"])
EOF
