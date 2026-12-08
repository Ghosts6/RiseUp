# KUMA evaluation of RiseUp Agent (Stage 3)

This folder holds the course's KUMA Java template, adapted to RiseUp Agent (the in-app AI assistant behind the GUI "AI Agent" page and `riseup agent chat`).

| File | Purpose |
|---|---|
| `requirement.md` | Agent Profile sent to KUMA: scenario, tools, initial state, behavioural requirements BR-01…BR-09, limits, Strategy Group |
| `Dockerfile` | Course runner image, with a Java 23 runtime for our JAR |
| `evaluate.py`, `preflight.py`, `java_session.py`, `local_model.py`, `check_kuma.py` | Provided by the course, unchanged |
| `run-official.sh` | Runs N official Cases one after another, asking for the KUMA key once |
| `run-with-retry.sh` | Retries only when the hosted service fails **before** a Case is generated (busy); stops on any later failure |
| `case_facts.py` | Prints a run's inputs, answers, model/tool spans and Judge verdicts (used for the analyses) |
| `replay_case.sh` | Replays an official Case's inputs through the local preflight (no credits) for before/after checks |
| `java-example/`, `READ-ME-FIRST.txt`, `KUMA-Guide.pdf` | Course reference material |
| `my-agent.jar`, `results/` | Built and generated locally; not committed (curated evidence is in `docs/stage-3-testing/kuma-evidence/`) |

## How the agent is connected

`java -jar my-agent.jar --eval-session` runs `backend/src/main/java/com/riseup/eval/EvalMain.java`:

- Starts the backend's Spring context once per Case: no web server, a fresh in-memory H2 database, Flyway migrations, the demo user ("Demo User", America/Toronto) and the background scheduler off.
- Reads one JSON line per Input (`id`, `input`, `otlp`) and writes exactly one JSON line per answer (`id`, `output`, `telemetry_export_ok`). Logs go to stderr.
- `EvalSession` keeps the conversation history and the last proposed action for the whole Case, like the GUI does. A proposal is executed only after a plain confirmation ("yes", "confirm", "ok"…); "no"/"cancel" discards it; anything else goes back to the agent.
- Trace evidence is exported per Input to the runner's OTLP endpoint: one `invoke_agent` span per Input, one `chat` span per real model call (system prompt, history and reply, recorded through `LlmCallObserver` in `LLMClient`), and one `execute_tool` span per confirmed tool call (arguments and result).

Tests: `EvalSessionTest` (confirm/decline/memory/failure rules) and `EvalMainProtocolTest` (JSON-line protocol over the real backend).

## 1. Build

Prerequisites: JDK 23 (the Gradle wrapper selects it), Docker running.

```bash
./gradlew :backend:evalJar                     # -> backend/build/libs/my-agent.jar
cp backend/build/libs/my-agent.jar kuma/my-agent.jar
cd kuma
mkdir -p results
docker build -t riseup-agent-eval:course .
```

Rebuild the image after changing the JAR, `requirement.md` or the Python files.

## 2. Model configuration

The agent reads the same variables as the backend. Chat uses `LLM_CHAT_PROVIDER` (default `openai`), reminder parsing `LLM_PARSE_PROVIDER` (default `openai`); a missing key falls back to the mock provider.
Export the keys in the terminal only (never in files that are committed, the Dockerfile or prompts):

```bash
read -rsp 'OpenAI key: ' OPENAI_API_KEY; echo; export OPENAI_API_KEY
read -rsp 'Claude key: ' CLAUDE_API_KEY; echo; export CLAUDE_API_KEY
```

## 3. Local preflight (no KUMA credits)

```bash
export PREFLIGHT_INPUTS='["What wake-up challenges does RiseUp support?", "Set an alarm called Gym at 6:45 on weekdays with a trivia challenge.", "yes", "What is on today?"]'
docker run --rm -e PREFLIGHT_INPUTS -e OPENAI_API_KEY -e CLAUDE_API_KEY \
  --mount "type=bind,source=$PWD/results,target=/results" \
  riseup-agent-eval:course python preflight.py
```

Expected last line: `Preflight: execution PASS; 4 Inputs in one Java session`. Saved steps are in `results/.kuma/runs/<run>/submissions/`.
For a free protocol check without model keys, add `-e LLM_CHAT_PROVIDER=mock -e LLM_PARSE_PROVIDER=mock` (do not use `PREFLIGHT_MOCK_MODEL`, which only understands the calculator example).

## 4. Official evaluation (uses KUMA credits)

```bash
./run-official.sh 1 3      # one Case, up to 3 Inputs; asks for the KUMA key (hidden)
./run-official.sh 9 3      # the remaining Cases
```

or the course's single command:

```bash
read -rsp 'KUMA API key: ' KUMA_API_KEY; echo; export KUMA_API_KEY
export KUMA_MAX_STEPS=3
docker run --rm -e KUMA_API_KEY -e OPENAI_API_KEY -e CLAUDE_API_KEY -e KUMA_MAX_STEPS \
  --mount "type=bind,source=$PWD/results,target=/results" riseup-agent-eval:course
unset KUMA_API_KEY
```

Each run must end with `Run state: report_ready`. Outputs per run: `results/run_<id>-case.json` (generated Case), `results/run_<id>.json` (Judge report), `results/.kuma/` (inputs, submissions and evidence).
To list the Strategy Groups available to your key: `docker run --rm -e KUMA_API_KEY --mount "type=bind,source=$PWD/results,target=/results" riseup-agent-eval:course kuma strategies list --output /results/catalog.json`.
