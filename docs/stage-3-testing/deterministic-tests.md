# RiseUp — Deterministic Component Tests (Stage 3, Section 4)

All suites run with one command and need no network, API keys or display:

```bash
./gradlew test                    # backend + cli + gui, then JaCoCo reports
./gradlew :backend:test           # one module
./gradlew :backend:test --tests '*Properties'   # property-based tests only
```

Reports: `<module>/build/reports/tests/test/index.html` (results) and `<module>/build/reports/jacoco/test/html/index.html` (coverage). CI (`.github/workflows/ci.yml`) runs all three suites on every push and uploads both reports.

## Results (latest run)

| Module | Tests | Failures | Line coverage | Branch coverage |
|---|---|---|---|---|
| backend | 389 | 0 | 90.7% | 71.7% |
| cli | 128 | 0 | 98.6% | 84.3% |
| gui | 75 | 0 | 76.0% | 53.5% |
| **total** | **592** | **0** | | |

Before Stage 3 the project had 40 backend tests, 5 CLI tests and no GUI tests (65.2% / 4.8% / 0% line coverage).

Kinds of test: unit tests (single class), integration tests (REST → service → H2 database → observers, real WebSocket, CLI → HTTP fake backend, GUI → HTTP fake backend), and property-based tests (jqwik, 1,000–2,000 generated inputs each). Every class covers normal behaviour, boundaries, invalid input and error handling where they apply.

## Traceability: feature → classes → tests

Each Stage 1/2 feature can be traced from its requirement (`docs/stage-1-design/feature-specification.md`) to its implementation (`docs/stage-2-implementation/stage-2-docs.md` §2.2) and to the tests below. AI behaviour of F04, F07, F09, F13 and F15 is also exercised by the KUMA behavioural tests ([behavioral-test-cases.md](./behavioral-test-cases.md)).

| Feature | Main classes | Tests |
|---|---|---|
| F01 Alarm management | `AlarmControllerService`, `AlarmSchedulerService`, `TimeUtil` | `AlarmApiTest`, `AlarmFlowIT`, `ApiFlowsTest`, `TimeUtilTest`, `TimeUtilProperties`, `RiseUpCliEndToEndTest`, `PagesGuiTest` (AlarmForm), `UiKitTest` |
| F02 Verification challenge | `VerificationTask` strategies, `VerificationTaskFactory`, `LlmObjectDetector` | `VerificationStrategiesTest`, `VerificationProperties`, `VerificationUnitTest`, `LlmObjectDetectorTest`, `ApiFlowsTest`, `PhotoFilesAndApiTest`, `PageHelpersTest` |
| F03 Post-wake check-in | `CheckInService` | `ApiFlowsTest`, `SchedulingTest`, `PagesGuiTest` (ringing/check-in events) |
| F04 AI escalation decision | `EscalationEngine`, `PromptBuilder`, `ResponseParser`, `LLMClient` | `EscalationFallbackTest` (+ 3 scenario classes), `EscalationPolicyTest`, `AiLayerTest`, `ResponseParserProperties`, `HttpProvidersTest` |
| F05 Multi-channel escalation | `ToolManager`, Twilio/Alexa/Firebase adapters | `ToolLayerTest`, `EscalationApiTest`, `EscalationFallbackTest` |
| F06 Contacts and preferences | `PreferencesService` | `ApiFlowsTest`, `PrefsAndInsightsTest`, `PhoneNumberProperties`, `PagesGuiTest` (Settings) |
| F07 Natural-language reminders | `NlParser`, `MockNlp`, `ReminderFactory` | `AiLayerTest`, `MockNlpProperties`, `AiWithFallbackTest`, `InteractiveCommandsTest`, `RiseUpCliEndToEndTest` |
| F08 Reminder management | `ReminderControllerService`, `ReminderFactory`, `DueParser` (CLI) | `ReminderApiTest`, `ReminderIT`, `ApiFlowsTest`, `DueParserTest`, `DueParserProperties`, `PagesGuiTest` (Tasks) |
| F09 AI prioritisation | `ReminderPrioritizer`, `ResponseParser` | `AiWithFallbackTest`, `AiLayerTest`, `ResponseParserProperties` |
| F10 Reminder escalation levels | `ReminderSchedulerService` | `ReminderEscalationLevelsTest` |
| F11 Behavioural learning | `LearningService`, `LearningNightlyJob` | `LearningServiceTest`, `SchedulingTest` |
| F12 Analytics | `AnalyticsService` | `PrefsAndInsightsTest`, `ApiFlowsTest`, `FormatterTest`, `PagesGuiTest` (Insights) |
| F13 AI recommendations | `RecommendationService` | `AiLayerTest`, `ApiFlowsTest`, `PagesGuiTest` (Recommendations) |
| F14 History and explanation | `HistoryService` | `ApiFlowsTest`, `EscalationApiTest`, `PageHelpersTest`, `PagesGuiTest` (History) |
| F15 Agent chat with tool actions | `AgentChatService`, `AgentToolService`, `EvalSession` | `AgentChatServiceTest`, `AgentBriefingAndToolsTest`, `EvalSessionTest`, `EvalMainProtocolTest`, `PagesGuiTest` (Agent); KUMA BT-K01…K10 |
| F16 Daily briefing | `BriefingService` | `AgentBriefingAndToolsTest`, `PagesGuiTest` (dashboard), `EvalSessionTest`; KUMA BT-K01, BT-L01 |

## Test classes and what they cover

### Backend (`backend/src/test/java/com/riseup/`)

| Test class | Tests | Classes / behaviour covered | Kind |
|---|---|---|---|
| `time/TimeUtilTest` | 51 | `TimeUtil`: HH:MM parsing and its boundaries (00:00, 23:59, 24:00), repeat patterns, next alarm time, quiet-hour windows across midnight, UTC↔local, DST | unit |
| `time/TimeUtilProperties` | 9 | the same rules as invariants over generated times, zones and patterns | property |
| `verification/VerificationStrategiesTest` | 73 | `MathTask`, `TriviaTask`, `CustomTask`, `SeriesTask`, `ObjectDetectionTask`, `VerificationTaskFactory` (incl. camera-failure fallback to math), `BasicImageDetector` | unit |
| `verification/VerificationProperties` | 5 | generated challenges accept only the right answer; config round-trips; series needs exactly N answers | property |
| `VerificationUnitTest`, `LlmObjectDetectorTest` | 8 | AI photo check with the local gate and fallback | unit |
| `ai/AiLayerTest` | 63 | `PromptBuilder`, `ResponseParser`, `LLMClient` routing, `MockProvider`, `MockNlp`, `NlParser` | unit |
| `ai/ResponseParserProperties`, `ai/MockNlpProperties`, `ResponseParserTest` | 10 | malformed model output only raises `ParseError`; ranking permutations; rule parser times and titles | property / unit |
| `ai/HttpProvidersTest` | 14 | `ClaudeProvider`, `OpenAIProvider` against a local fake HTTP server: request format, errors, timeouts | integration |
| `reminder/AiWithFallbackTest` | 10 | F07 parse and F09 prioritisation with LLM success, invalid ranking and outage (rule fallback) | unit |
| `EscalationFallbackTest` (+ 3 nested scenario classes), `EscalationPolicyTest`, `EscalationApiTest` | 12 | F04/F05: LLM outage, prose reply, disabled channel, quiet hours, missing phone, follow-up chain | integration |
| `tools/ToolLayerTest` | 16 | `ToolManager`, Twilio/Alexa/Firebase adapters (mock and live against a fake server), TwiML/JSON escaping | unit / integration |
| `prefs/PhoneNumberProperties` | 3 | phone normalisation and rejection | property |
| `ApiFlowsTest` | 30 | end-to-end REST flows for alarms, verification, check-in, reminders, preferences/contacts, insights, recommendations, history | integration |
| `AlarmApiTest`, `ReminderApiTest`, `PrefsAndInsightsTest`, `HealthAndSystemTest`, `AlarmFlowIT`, `ReminderIT`, `HealthIT` | 22 | REST validation (422/409), 20-alarm limit, health status | integration |
| `ReminderEscalationLevelsTest` | 4 | F10 re-send at +5/+15 and missed at +25 from the first notification; completion stops it | integration |
| `LearningServiceTest` | 6 | F11 profile aggregation, wake hour in the user's time zone, insufficient data | unit |
| `scheduling/SchedulingTest` | 4 | job scheduler and nightly learning job | unit |
| `agent/AgentChatServiceTest`, `AgentBriefingAndToolsTest` | 14 | F15/F16 intent routing, tool-proposal extraction, tool execution, briefing contents | unit |
| `LiveEventsWebSocketTest` | 2 | live dashboard events over a real WebSocket | integration |
| `eval/EvalSessionTest` | 30 | KUMA eval session: proposal shown but not saved; natural confirmations run exactly the proposal; a "yes" with a change, or with quoted material, is handled correctly; declines save nothing; validation errors, model failures and timeouts reported honestly; history kept | unit |
| `eval/EvalMainProtocolTest` | 3 | `--eval-session` JSON-line protocol over the real backend: one line per input, matching ids, state across inputs, EOF | integration |

### CLI (`cli/src/test/java/com/riseup/cli/`)

| Test class | Tests | Covered | Kind |
|---|---|---|---|
| `RiseUpCliEndToEndTest` | 65 | every `riseup` command through Picocli against a fake backend: arguments, request bodies, output, exit codes 0/1/2 | integration |
| `command/IoAndRegistryTest` | 23 | `CommandRegistry`, `Io` prompts and confirmations, `ConnectionConfig` | unit |
| `commands/InteractiveCommandsTest` | 10 | interactive `agent chat`, `remind` confirmation, suggestions | unit |
| `commands/PhotoFilesAndApiTest` | 10 | photo file checks and `ApiClient` error handling | unit |
| `format/FormatterTest` | 8 | table and JSON formatters | unit |
| `commands/DueParserTest`, `DueParserProperties` | 12 | `--due` forms, impossible times, huge relative values | unit / property |

### GUI (`gui/src/test/java/com/riseup/gui/`)

| Test class | Tests | Covered | Kind |
|---|---|---|---|
| `ui/PagesGuiTest` | 26 | headless TestFX: each page's buttons and fields send the right REST calls and show the results | integration |
| `ui/pages/PageHelpersTest` | 17 | page logic (photo size/type checks, history row mapping, settings payloads) | unit |
| `api/GuiApiClientTest`, `api/WsClientTest` | 13 | GUI HTTP and WebSocket clients against a fake server | integration |
| `ui/components/UiKitTest` | 10 | time validation and shared UI helpers | unit |
| `agent/AgentChatStoreTest`, `audio/AlarmSoundsTest`, `model/LiveEventTest`, `ui/ShellSmokeTest` | 9 | chat history store, sound catalog, live-event parsing, shell start-up | unit |

## Defects found by the tests and fixed

Each one was first shown by a failing test, fixed with the smallest change, then retested.

| # | Defect | Fix | Test |
|---|---|---|---|
| 1 | F10 reminder re-sends at +20/+30 instead of +5/+15 | offsets measured from the first notification | `ReminderEscalationLevelsTest` |
| 2 | F11 typical wake hour computed in UTC | convert to the user's time zone | `LearningServiceTest` |
| 3 | A trivia answer key pointed at the wrong option | corrected answer index | `VerificationStrategiesTest` |
| 4 | Preferences accepted invalid channels, times and delays; no warning when every channel was off | validation plus warning | `ApiFlowsTest` |
| 5 | Reminder priority and repeat values were not validated | validators in `ReminderFactory` | `ApiFlowsTest` |
| 6 | GUI History read the wrong id field ("Untitled", "Escalation 0 not found") | read `id`, `event`, `details` | `PagesGuiTest`, `PageHelpersTest` |
| 7 | Null values crashed Alexa webhook, history explain and push (`Map.of` with null) | null-safe maps | `ToolLayerTest`, `ApiFlowsTest` |
| 8 | TwiML / Alexa payloads were not escaped | XML escaping, JSON via Jackson | `ToolLayerTest` |
| 9 | A recommendation could be accepted twice | 409 when not pending | `ApiFlowsTest` |
| 10 | CLI could not read input on JDK 22+ and dropped the parse suggestion | console detection and error detail | `InteractiveCommandsTest` |
| 11 | Rule parser misread "p.m." and left time words in titles | regex and title cleanup | `AiLayerTest`, `MockNlpProperties` |
| 12 | GUI accepted 24:00 | strict time parsing | `UiKitTest` |
| 13 | CLI crashed on `--due "in 99999999999999 hours"` (found by property testing) | turned into the normal usage error | `DueParserTest`, `DueParserProperties` |

More on the testing approach: [test-automation-strategy.md](./test-automation-strategy.md).
