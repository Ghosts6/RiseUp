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
