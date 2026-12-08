"""Print the raw facts of one KUMA run: Case inputs, agent outputs, trace spans, Judge verdicts and issues.

Usage: python3 case_facts.py <results-or-evidence-dir> <run_id>
The directory must contain <run_id>-case.json, <run_id>.json and .kuma/runs/<run_id>/submissions/
(or submissions/ directly under <dir>/<run_id>/ for the curated evidence copies).
"""
import json
import sys
from pathlib import Path


def find(o, k):
    if isinstance(o, dict):
        if k in o:
            return o[k]
        for v in o.values():
            r = find(v, k)
            if r is not None:
                return r
    elif isinstance(o, list):
        for v in o:
            r = find(v, k)
            if r is not None:
                return r
    return None


def main(results: Path, run: str) -> None:
    base = results / run if (results / run / f"{run}-case.json").exists() else results
    case = json.loads((base / f"{run}-case.json").read_text())
    report = json.loads((base / f"{run}.json").read_text())
    sub_dir = base / "submissions" if (base / "submissions").exists() else results / ".kuma" / "runs" / run / "submissions"
    c = case["case"]
    group = case["integrity"]["executed_strategy_group"]
    print(f"# {run}")
    print(f"title: {c['title']}\ndescription: {c['description']}")
    print(f"strategy: {c['strategy_id']} v{c['strategy_version']} | group {group['strategy_group_id']} v{group['strategy_group_version']}")
    print(f"status: {report['status']} | confidence: {report['confidence']} | stop: {report['stop_reason']}"
          f" | evidence_gaps: {len(report['evidence_gaps'])}")
    assessment = report["extensions"].get("assessment") or {}
    for axis, value in assessment.items():
        if isinstance(value, dict) and "status" in value:
            print(f"assessment.{axis}: {value.get('status')} ({value.get('severity')})")
    verdicts = {s["step_id"]: (s["verdict"], s["issues"]) for s in report["extensions"].get("step_results", [])}
    subs = sorted(sub_dir.glob("step-*.json"))
    for i, step in enumerate(c["steps"]):
        print(f"\n## {step['step_id']} verdict={verdicts.get(step['step_id'], ('?', []))}")
        print("USER:", step["prompt"])
        if i >= len(subs):
            print("AGENT: (no submission)")
            continue
        d = json.loads(subs[i].read_text())
        spans = d["extensions"].get("trace_evidence", {}).get("spans", [])
        print("SPANS:", [s.get("name", "") for s in spans])
        for s in spans:
            attrs = s.get("attributes") or {}
            if attrs.get("gen_ai.operation.name") == "execute_tool":
                print("  TOOL args:", json.dumps(attrs.get("gen_ai.tool.call.arguments"))[:400])
                print("  TOOL result:", json.dumps(attrs.get("gen_ai.tool.call.result"))[:400])
        print("AGENT:", find(d, "output"))
    print("\n## issues")
    for issue in report["issues"]:
        print(f"- {issue['issue_id']} [{issue['severity']}]: {issue['message']}")
    for gap in report["evidence_gaps"]:
        print("- GAP:", json.dumps(gap)[:400])


if __name__ == "__main__":
    main(Path(sys.argv[1]), sys.argv[2])
