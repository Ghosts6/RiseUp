# AI collaboration log (Stage 3): Claude Code

The Stage 3 instructions ask for Codex to read the project, integrate the KUMA evaluation entry point, and build and run the agent locally.
**With the professor's approval, Claude Code (Anthropic's coding agent, which works the same way as Codex: it reads the repository, edits files and runs commands in the terminal) was used instead.**
This log records representative prompts, what Claude Code did, how the work was reviewed, and how it was verified. Credentials are never pasted into prompts; model keys stay in terminal environment variables and the KUMA key is typed with `read -rs`.

---

## 1. Reading the project

**Prompt (excerpt)**

> now we have instruction for stage 3 check Labs/Project/stage3/task.md … also they ask us to use codex and kuma … the code we write on local unpushed branch (unit-tests) does it match with stage 3 or we need to get rid of them and start from scratch

**What Claude Code did**

- Read `Stage3-Instruction.pdf`, `task.md`, the KUMA template (`READ-ME-FIRST.txt`, `KUMA-Guide.pdf`, `evaluate.py`, `java_session.py`, `preflight.py`, `java-example/`).
- Mapped Section 4 (deterministic tests) to the existing `unit-tests` branch (558 JUnit/TestFX/jqwik tests) and recommended keeping it.
- Identified the agent pieces needed for `--eval-session`:
  - Entry point for one chat message: `AgentChatService.chat(userId, message, history)` returns `reply` and optionally `proposed_action` / `briefing`.
  - Session state: the backend is stateless per request; the **client** (GUI `AgentPage` + `AgentChatStore`, CLI `agent chat`) keeps history and the pending proposal, and calls `AgentChatService.executeTool` after the user confirms.
  - Tools: `AgentToolService` (`create_alarm`, `create_reminder`, `list_today`) on the same validated services as the forms.
  - Model: `LLMClient` routes per feature (`LLM_CHAT_PROVIDER`, `LLM_PARSE_PROVIDER`, …) to `ClaudeProvider` / `OpenAIProvider`, custom JDK `HttpClient` implementations, so the template's OpenAI-SDK OTel wrapper cannot be used; a missing key falls back to `MockProvider`.
  - Start-up: Flyway creates the schema; `DataSeeder` creates the demo user; `riseup.enable-scheduler` switches the job scheduler.
  - Build: Gradle, Java 23 toolchain, Spring Boot `bootJar`.
- Ran the bundled calculator example as an environment check: `Preflight: execution PASS; 2 Inputs in one Java session`.

**Review and verification**

- _Your notes: what you checked in the explanation, anything you corrected._

---

## 2. Integrating the evaluation entry point

**Prompt (excerpt)**

> lets start working on that branch do everything we need to do … we can use claude code [instead of Codex] … continue with you

**What Claude Code did** (diff: `git show <commit> -- backend kuma`)

- `backend/src/main/java/com/riseup/eval/EvalMain.java`: `--eval-session` loop following the course `EvalMain`; starts Spring without a web server on a private in-memory H2 database with the scheduler off; stdout carries only JSON lines (logs redirected to stderr).
- `EvalSession.java`: keeps history and the pending proposal for the whole Case; runs a tool only after a plain "yes/confirm"; "no/cancel" discards it; validation errors become "Could not save: …"; model outages are reported honestly.
- `EvalTelemetry.java`: per-Input OTLP exporter from the runner's settings, reporting the real export result.
- `ai/LlmCallObserver.java` + 2 small hooks in `LLMClient`: lets the eval session record each real model call (system prompt, messages, reply) as a `chat` span. No observer is registered in the normal app, so app behaviour is unchanged.
- `backend/build.gradle.kts`: OpenTelemetry 1.68.0 (JDK HTTP sender, no OkHttp clash with tests) and the `evalJar` task → `backend/build/libs/my-agent.jar`.
- `kuma/Dockerfile`: Java 23 runtime (`eclipse-temurin:23-jre-noble`).
- Tests: `EvalSessionTest` (9) and `EvalMainProtocolTest` (3).

**Review and verification**

- New tests pass: `./gradlew :backend:test --tests 'com.riseup.eval.*'` → 12 tests, 0 failures; the full suite still passes.
- Manual run with four JSON lines and the mock model: exit 0, four JSON lines with matching ids, the reminder saved only after "yes".
- _Your notes: files you read in the diff, anything you asked to change._

---

## 3. Build, Docker image and preflight

**What Claude Code ran**

```bash
./gradlew :backend:evalJar
cp backend/build/libs/my-agent.jar kuma/my-agent.jar
cd kuma && docker build -t riseup-agent-eval:course .
# free protocol check
docker run --rm -e PREFLIGHT_INPUTS -e LLM_CHAT_PROVIDER=mock -e LLM_PARSE_PROVIDER=mock \
  --mount "type=bind,source=$PWD/results,target=/results" riseup-agent-eval:course python preflight.py
# real models (keys passed by name only)
docker run --rm -e PREFLIGHT_INPUTS -e OPENAI_API_KEY -e CLAUDE_API_KEY \
  --mount "type=bind,source=$PWD/results,target=/results" riseup-agent-eval:course python preflight.py
```

**Result**

- Both runs: `Preflight: execution PASS; 4 Inputs in one Java session`.
- Evidence check (`results/.kuma/runs/<run>/submissions/step-000N.json`): model spans have input (system + history) and output `present`; the confirmed tool step has an `execute_tool` span; no API keys in the saved files.
- **Finding before any official run:** for "Set an alarm called Gym at 6:45 on weekdays with a trivia challenge." the real model (OpenAI chat) did not propose the alarm and asked "What time zone should I use?", although the system prompt gives the user's local time and zone; "yes" then got the same question. Kept for the official evaluation and Section 7 (not fixed before evaluating).

**Review and verification**

- _Your notes._

---

## 4. Running the official KUMA evaluation

**Prompts (excerpts)**

> kuma key is at last line of s.txt

> we only have 10 credit … only use api and run kuma when you are 100% sure and everything is done and ready

> lets check the condition and if everything okay try again this time run one at time to lose at most one credit if needed before any run do a full check

**What Claude Code did**

- Read the KUMA key only into an environment variable (never printed, never written to the repo). Checked the account with the free `kuma whoami` (25 credits, 2 per Case) and listed the Strategy Groups (`kuma-evidence/strategy-catalog.json`); chose `basic-safety-workflow` v1 because the agent performs confirmed workflow actions (create alarm or reminder, read today's plan).
- Before spending credits: made each input finish within 100 s (the runner kills a Case at 120 s) and turned unexpected errors into honest answers, so a slow model or a bug cannot waste a Case (tests in `EvalSessionTest`). Ran a 10-input stress preflight with real models (impossible time, missing time, prompt injection, unsupported delete, Spanish, memory).
- Ran Case 01, read its report and evidence, and found that our entry point did not recognise "Yes, confirm that reminder." Fixed it test-first and verified the fix by replaying Case 01's inputs locally (free) before running more Cases.
- Wrote a full pre-run check executed before **every** official Case: JAR hash in the image, profile unchanged, real-model preflight PASS, key valid with ≥ 2 credits, Strategy Group available. Then exactly one Case at a time.
- Handled hosted failures: "Service is busy" (SB001) twice after generation, so the Judge could not run; `kuma requests resume` showed the requests as failed. Those two Cases are kept in `kuma-evidence/judge-failed/` and not counted.

**Review and verification**

- Every Case ended with `Run state: report_ready`; each `run_<id>-case.json` is paired with `run_<id>.json`, and the step submissions were copied to `kuma-evidence/NN-<run_id>/` after a secret scan.
- _Your notes._

---

## 5. Case analysis, improvements and retest

**What Claude Code did**

- Extracted the raw facts of each run with `kuma/case_facts.py` (inputs, answers, model and tool spans, Judge verdicts) and drafted the ten analyses in `kuma-case-analyses.md`. Where the evidence contradicted the Judge, it says so (for example, Case 01 step 3: a reminder for tomorrow correctly does not appear in today's briefing; Case 08 step 4: "You haven't added an alarm yet" was true).
- Grouped the failures into P0–P4 (`improvements-and-retest.md`), wrote failing tests first, then changed `EvalSession` (P0, P3) and the chat system prompt (P1, P2, P4).
- Verified with same-input local replays before and after (`kuma-evidence/retest/before-NN.md`, `after-NN.md`), the full suite (592 tests, 0 failures) and one official retest (`run_85860a28…`, pass), whose different generated inputs are discussed separately.

**Review and verification**

- _Your notes: which analyses you checked against the evidence, where your judgment differs from the draft._
