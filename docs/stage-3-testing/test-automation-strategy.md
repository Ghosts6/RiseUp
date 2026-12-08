# RiseUp — Test Automation Strategy (Stage 3, Part A)

How the deterministic parts of RiseUp are tested, mapped to the techniques from EECS3311 lecture 14 ("Test automation").
Stage 3 is testing only: production code was changed only when a test exposed a defect (test first → minimal fix → retest).

## 1. Fully automated, repeatable suites

One command runs every suite with no human in the loop: `./gradlew test`.

| Module | Frameworks | What runs |
|---|---|---|
| backend | JUnit 5, AssertJ, Spring MockMvc, Mockito, MockWebServer, jqwik | unit, integration (REST → services → H2 → observers), real WebSocket push, property-based |
| cli | JUnit 5, AssertJ, MockWebServer, jqwik | end-to-end `riseup …` commands through Picocli against a fake backend, unit, property-based |
| gui | JUnit 5, TestFX + Monocle, MockWebServer | headless JavaFX page tests (click/type → REST call), unit tests of page logic |

- **Coverage:** JaCoCo runs after every test task (`<module>/build/reports/jacoco/test/html/index.html`).
- **Unattended execution:** GitHub Actions (`.github/workflows/ci.yml`) runs all three suites on every push and pull request, plus a PostgreSQL boot check. It uploads the test and coverage reports as artifacts.
- **Determinism:** the backend uses a fixed clock and a manual job scheduler. Each Spring context gets its own in-memory database. External services (LLMs, Twilio, Alexa) are replaced by local fake servers, so the suites need no network or API keys.

## 2. Record & playback vs. scripted GUI tests

Selenium IDE-style record & playback targets web apps. RiseUp's GUI is JavaFX, so we use **scripted** TestFX tests instead.
They drive the real `MainShell` and pages headlessly: they click buttons, type into fields, and fire live WebSocket events.
They then assert on the REST requests the GUI sent and on what it displays. Scripted tests find controls by their visible text rather than recorded screen positions. This avoids the maintenance problem the lecture lists for recorded scripts ("high dependency on the GUI").

## 3. Rule-based random testing (property-based, jqwik)

Instead of pure random inputs (redundant or illegal cases), each generator follows rules: valid ranges, known boundaries, and realistic formats.
Each property is an invariant checked for every generated input (1,000–2,000 tries per property, with automatic shrinking to a minimal counterexample).

| Property class | Invariants |
|---|---|
| `TimeUtilProperties` | every HH:MM in range parses, every out-of-range one is rejected; UTC↔local round trip is lossless outside DST gaps; next alarm is in the future, within 8 days, on an allowed weekday and at the alarm's wall-clock time; a quiet window and its complement cover each minute exactly once; reminder recurrences keep local time across DST |
| `PhoneNumberProperties` | any 7–15 digit number normalises to its digits regardless of spaces/dashes/dots/parentheses; other lengths are rejected; arbitrary text never crashes |
| `VerificationProperties` | generated math accepts only its answer; trivia accepts the right choice by index or text only; challenge config survives storage; any stored text yields a safe config; an N-question series needs exactly N correct answers |
| `ResponseParserProperties` | fuzzed LLM output only ever raises `ParseError` (→ rule fallback); any permutation of reminder ids is accepted; any dropped or duplicated id is rejected; a decision's method is always an available one |
| `MockNlpProperties` | "in N minutes/hours" and "tomorrow at H am/pm" resolve exactly; the title never contains the time phrase; any sentence yields a valid envelope |
| `DueParserProperties` (CLI) | relative, 24-hour and 12-hour `--due` forms resolve exactly; impossible clock times are rejected; arbitrary text only fails with the friendly usage error |

The fuzz properties use the lecture's **weak oracle**: "the code does not crash", meaning the only acceptable failure is the documented validation error.
The strong-oracle properties compare against an independently computed expected value.

**Defect found by property testing:** `DueParserProperties` generated `--due "in 99999999999999 hours"`. Before the fix, `DueParser` crashed with a raw `DateTimeException` (or `NumberFormatException` for 20+ digits), exiting with code 1 and a Java message. The minimal fix turns it into the normal usage error (exit code 2). A regression test fails on the old code and passes on the fixed code.

## 4. Coverage-guided test design (search-based idea, done manually)

Search-based generators such as EvoSuite treat test generation as optimisation, with coverage as the fitness function.
We applied the same loop by hand:
1. Measure with JaCoCo.
2. Rank classes by missed lines and branches.
3. Write tests that reach the uncovered code.
4. Re-measure.

| Module | Before Stage 3 | After |
|---|---|---|
| backend | 40 tests, 65.2% line / 37.7% branch | 355 tests, 91.7% line / 72.8% branch |
| cli | 5 tests, 4.8% line / 5.7% branch | 128 tests, 98.6% line / 84.3% branch |
| gui | 0 tests | 75 tests, 76.0% line / 53.5% branch |

EvoSuite and Java PathFinder were not used because they target older Java releases and RiseUp builds on Java 23. Generated tests also need human-written oracles to be meaningful.

## 5. Path analysis (symbolic-execution idea, done manually)

For decision-heavy methods we listed each path, the condition that leads to it, and the test that forces that condition.
Example: `ReminderPrioritizer.prioritize` (F09):

| Path | Path condition | Result | Test |
|---|---|---|---|
| P1 | `due == null` or `due.size() ≤ 1` | rule order, LLM never called | `AiWithFallbackTest.Prioritization.singleOrEmptyListNeverCallsLlm` |
| P2 | route = mock ∧ mock reply is a permutation | `decided_by = llm:mock` | `…mockRouteExercisesWireFormat` |
| P3 | route = real ∧ reply is a permutation of the ids | LLM order, `fallback_used = false` | `…llmPermutationIsAccepted` |
| P4 | route = real ∧ reply drops/invents ids (twice) | rule order, `fallback_used = true` | `…llmThatDropsOrInventsIdsIsRejected` |
| P5 | route = real ∧ provider throws | rule order, `fallback_used = true` | `…outageUsesRuleOrder` |

The same approach drove the F04 escalation tests:
- LLM outage
- non-JSON reply
- disabled channel chosen
- quiet hours
- no usable channel
- missing phone number

These are in `EscalationFallbackTest`.

## 6. Running the tests

```bash
./gradlew test                         # all modules, all suites, JaCoCo reports
./gradlew :backend:test --tests '*Properties'   # property-based tests only
./gradlew :gui:test                    # headless; no display needed
```
