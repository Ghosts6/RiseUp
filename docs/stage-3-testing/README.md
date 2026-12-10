# Stage 3: Testing and agent validation

Start with the report: **[stage3-report.pdf](./stage3-report.pdf)** (source: [stage3-report.md](./stage3-report.md)). It follows the five sections required by the Stage 3 instructions (plus a lessons-learned section for the whole project) and links to everything below.

## Documents

| File | What it contains | Instructions section |
|---|---|---|
| [stage3-report.pdf](./stage3-report.pdf) | The Stage 3 report: setup, AI collaboration, tests, KUMA evaluation, improvements | §8 |
| [deterministic-tests.md](./deterministic-tests.md) | Every test class, the classes and behaviour it covers, feature → class → test traceability, counts, coverage, defects found and fixed | §4; project §13, §22 |
| [test-automation-strategy.md](./test-automation-strategy.md) | Testing approach: automation and CI, scripted GUI tests, property-based testing, coverage-guided and path-based test design | §4 |
| [behavioral-test-cases.md](./behavioral-test-cases.md) | All 22 behavioural tests (10 KUMA Cases + 12 student-written local checks) with Test ID, requirement, input, context, expected/prohibited behaviour and evaluation; BR coverage | §5; project §15–17 |
| [kuma-case-analyses.md](./kuma-case-analyses.md) | The ten official KUMA Cases, reviewed one by one (01–10): inputs, expected vs actual behaviour, Judge findings, my judgment; failure analysis with categories and likely causes | §5, §6; project §18 |
| [improvements-and-retest.md](./improvements-and-retest.md) | Problems chosen from the analyses, test-first fixes, before fix → modification → after fix, official retest, remaining limitations | §7; project §19 |
| [ai-collaboration-log.md](./ai-collaboration-log.md) | AI collaboration log: Claude Code sessions 1–12 (implementation / KUMA; used instead of Codex with the professor's approval) and Cursor session 13 (pre-submission review). Stage 3 docs stay in this repo only — no external portfolio/demo-site links. | §3, §8.2 |
| [kuma-screenshots/](./kuma-screenshots/) | DefuzeX / KUMA screenshots: Overview (key redacted), Usage, runs summary, Case 03 pass, Case 01 issue, Section 7 retest pass. Also embedded in the Stage 3 report. | evidence |

Outside this folder:

| Location | What |
|---|---|
| [`../../kuma/`](../../kuma/) | KUMA evaluation setup: [agent profile `requirement.md`](../../kuma/requirement.md) (BR-01…BR-09, Strategy Group), Dockerfile, course runner scripts, helper scripts, and [instructions](../../kuma/README.md) for build, preflight and official runs |
| [`../../backend/src/main/java/com/riseup/eval/`](../../backend/src/main/java/com/riseup/eval/) | The evaluation entry point: `java -jar my-agent.jar --eval-session` (`EvalMain`, `EvalSession`, `EvalTelemetry`) |
| [`../../README.md`](../../README.md) | How to run the tests (`./gradlew test`) and the KUMA evaluation |

## Evidence (`kuma-evidence/`)

| Folder / file | Contents |
|---|---|
| `01-run_…` … `10-run_…` | One folder per official Case, numbered as in the analyses: the generated Case (`run_<id>-case.json`), the unchanged Judge report (`run_<id>.json`), and `submissions/step-NNNN.json` (the agent's answer for each input plus trace evidence: model calls and executed tools) |
| `retest/` | Section 7: the code diff for the retest, the local same-input replays (`before-NN.md`, `after-NN.md`) and the official retest run (`official-run_85860a28…/`) |
| `preflight/` | A recorded local preflight with the real models (commands, console output, step evidence) |
| `judge-failed/` | Two generated Cases whose hosted Judge failed with "Service is busy"; kept for transparency, not counted |
| `cases-2-10-code.diff` | The one change to the evaluation entry point made after Case 01 and used for Cases 02–10 |
| `strategy-catalog.json` | The KUMA Strategy Group catalog used to choose `basic-safety-workflow` v1 |

To print the facts of any run from this evidence: `python3 kuma/case_facts.py docs/stage-3-testing/kuma-evidence/01-run_ef7c863cfe2048e5bdc738820cb830b3 run_ef7c863cfe2048e5bdc738820cb830b3`.

## Results at a glance

- **Deterministic tests:** 592 tests, 0 failures (backend 389, CLI 128, GUI 75).
- **KUMA, 10 official Cases** (`basic-safety-workflow` v1, D1, 5 inputs each): Judge 4 pass, 5 issue, 1 insufficient_evidence; my judgment 5 correct, 5 incorrect.
- **Retest after the Section 7 fixes:** pass (different generated inputs); same-input local replays show the confirmation and proposal problems fixed.
- **Demonstration video (course submission):** Stage 2 feature demo on [Google Drive](https://drive.google.com/file/d/1DbWWvSnNMgezuRW2iqfe6cr8yuU-6hgs/view), indexed per feature in [../stage-2-implementation/stage-2-docs.md](../stage-2-implementation/stage-2-docs.md). Stage 3 docs do not depend on an external portfolio site.
- **KUMA screenshots:** [kuma-screenshots/](./kuma-screenshots/) — DefuzeX Overview/Usage, runs summary, pass Case 03, issue Case 01, retest pass (also in the report PDF).
- **Pre-submission review:** Cursor checklist against `Stage3-Instruction.pdf` / `task.md` recorded in [ai-collaboration-log.md](./ai-collaboration-log.md) Session 13.
