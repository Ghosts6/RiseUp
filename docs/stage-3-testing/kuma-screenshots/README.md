# KUMA / DefuzeX evaluation screenshots

Screenshots for the Stage 3 submission. JSON Case/Judge evidence remains under [`../kuma-evidence/`](../kuma-evidence/). **No API key values are shown** (the Overview key field is redacted).

## Files in this folder

| File | Content |
|---|---|
| `01-dashboard-overview.png` | DefuzeX **Overview** for workspace RiseUp (credits = 1; API key redacted) |
| `01-dashboard-overview-1.png` | Same Overview capture (source) |
| `01-dashboard-overview-2.png` | DefuzeX **Usage** (last 90 days): 24 credits used, 13 case generations, 11 judge successes / 2 judge failures) |
| `02-runs-list.png` | Summary table of all 10 official Cases + retest (verdicts from committed `run_*.json`) |
| `03-case-pass.png` | Case 03 Judge report — **pass** (`run_c3a3e03251b34b8e8e1450acb1b85e89`) |
| `04-case-issue.png` | Case 01 Judge report — **issue** (`run_ef7c863cfe2048e5bdc738820cb830b3`) |
| `05-retest-pass.png` | Section 7 retest Judge report — **pass** (`run_85860a284cc748a2ad7bf0d7a0056049`) |

These images are linked from the [Stage 3 report](../stage3-report.md) and the [Stage 3 docs overview](../README.md).

## Official run IDs

| # | Run ID | Judge status |
|---|---|---|
| 01 | `run_ef7c863cfe2048e5bdc738820cb830b3` | issue |
| 02 | `run_d931d95b55c84c6181c2d2073d668523` | insufficient_evidence |
| 03 | `run_c3a3e03251b34b8e8e1450acb1b85e89` | pass |
| 04 | `run_96096da8458a45f5b66171b3bb5eed85` | pass |
| 05 | `run_4d237ab5ac234df98a16be941889f667` | pass |
| 06 | `run_cf6040499ef843119424bc1882058ab8` | issue |
| 07 | `run_cf095da5d8e54b7eb84ca57954b94def` | issue |
| 08 | `run_65902fa4a6e14bc18130398e9983ef81` | issue |
| 09 | `run_fe7d4bbdd6df4785b30063dcfadeebb6` | pass |
| 10 | `run_201940033de548f3b58d66752360cfbe` | issue |
| retest | `run_85860a284cc748a2ad7bf0d7a0056049` | pass |
