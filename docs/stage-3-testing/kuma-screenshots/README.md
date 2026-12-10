# KUMA / DefuzeX evaluation screenshots

UI screenshots of the hosted KUMA evaluation on [defuzex.ai](https://defuzex.ai/). JSON Case/Judge evidence remains under [`../kuma-evidence/`](../kuma-evidence/). **Do not include API keys, secret values, or personal tokens in any screenshot.**

## What to capture (minimum)

Save PNG/JPG files in this folder with these names:

| File | What to show |
|---|---|
| `01-dashboard-overview.png` | Account Overview / dashboard after sign-in (credits / usage OK; **blur or crop any secret key**) |
| `02-runs-list.png` | List/history of evaluation runs so several RiseUp Cases are visible |
| `03-case-pass.png` | One **pass** Case open (recommended: Case 03 `run_c3a3e03251b34b8e8e1450acb1b85e89` or Case 04 / 05 / 09) — status, steps, Judge result |
| `04-case-issue.png` | One **issue** Case open (recommended: Case 01 `run_ef7c863cfe2048e5bdc738820cb830b3` or Case 06 / 07 / 08 / 10) |
| `05-retest-pass.png` | Section 7 retest run `run_85860a284cc748a2ad7bf0d7a0056049` showing **pass** |

Optional but useful:

| File | What to show |
|---|---|
| `06-case-insufficient-evidence.png` | Case 02 `run_d931d95b55c84c6181c2d2073d668523` |
| `07-trace-or-evidence.png` | Trace / evidence panel for any Case (model or `execute_tool` visible, no keys) |

## How to take them on defuzex.ai

1. Open **https://defuzex.ai/** and sign in with your **course account**.
2. Click your **avatar → Overview** (same place you created the API key). Screenshot the overview → save as `01-dashboard-overview.png`. Hide any secret key text.
3. Find **Evaluations / Runs / History** (wording varies). Open the list of past runs → `02-runs-list.png`.
4. Search or scroll to each run ID below, open the run, wait until the Judge status and steps are visible, then screenshot:
   - pass example → `03-case-pass.png`
   - issue example → `04-case-issue.png`
   - retest → `05-retest-pass.png`
5. On macOS: `Cmd+Shift+4` (region) or `Cmd+Shift+5`. Prefer the DefuzeX window only, not your whole desktop with other secrets.

## Official run IDs (search these in the UI)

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

If the UI shows a shorter label, paste part of the run id into search (e.g. `ef7c863c` or `85860a28`).

## After you save the images

Tell the agent (or run locally) to commit and push this folder, and to refresh `stage3-report.pdf` if the screenshot section was still a placeholder.
