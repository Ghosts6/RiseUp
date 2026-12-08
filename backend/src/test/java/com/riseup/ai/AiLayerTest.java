package com.riseup.ai;

import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** ResponseParser output validation, LLMClient routing/retry, PromptBuilder, MockProvider and MockNlp. */
class AiLayerTest {
    private final ResponseParser parser = new ResponseParser();
    private static final List<String> METHODS = List.of("call", "sms", "push");

    // ------------------------------------------------------------------ ResponseParser

    @Nested class Decisions {
        @Test void validDecisionIsParsedFromSurroundingProse() {
            ResponseParser.DecisionDto d = parser.parseDecision(
                    "Here you go:\n{\"method\":\"sms\",\"reasoning\":\"worked before\",\"confidence\":0.8,\"fallback\":\"call\"}\nThanks",
                    METHODS);
            assertThat(d).isEqualTo(new ResponseParser.DecisionDto("sms", "worked before", 0.8, "call"));
        }

        @Test void methodOutsideAvailableListIsRejected() {
            assertThatThrownBy(() -> parser.parseDecision("{\"method\":\"alexa\"}", METHODS))
                    .isInstanceOf(ResponseParser.ParseError.class).hasMessageContaining("alexa");
            assertThatThrownBy(() -> parser.parseDecision("{\"reasoning\":\"x\"}", METHODS))
                    .isInstanceOf(ResponseParser.ParseError.class);
        }

        @Test void invalidFallbackIsDroppedAndOptionalFieldsDefault() {
            ResponseParser.DecisionDto d = parser.parseDecision(
                    "{\"method\":\"call\",\"fallback\":\"carrier_pigeon\",\"confidence\":null}", METHODS);
            assertThat(d.fallback()).isNull();
            assertThat(d.confidence()).isNull();
            assertThat(d.reasoning()).isEmpty();
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"Sure! A phone call is best.", "} backwards {", "{\"method\": }"})
        void nonJsonRepliesAreParseErrors(String text) {
            assertThatThrownBy(() -> parser.parseDecision(text, METHODS)).isInstanceOf(ResponseParser.ParseError.class);
        }
    }

    @Nested class Reminders {
        @SuppressWarnings("unchecked")
        private Map<String, Object> draft(Map<String, Object> envelope) { return (Map<String, Object>) envelope.get("draft"); }

        @Test void rawDraftIsNormalised() {
            Map<String, Object> out = parser.parseReminder(
                    "{\"title\":\"  Gym \",\"due_at\":\"2026-11-09 07:30\",\"priority\":\"URGENT\",\"category\":\"Fitness\",\"repeat\":\"daily\"}");
            assertThat(out.get("status")).isEqualTo("ok");
            assertThat(draft(out)).containsEntry("title", "Gym").containsEntry("due", "2026-11-09T07:30")
                    .containsEntry("priority", "medium").containsEntry("category", "other")
                    .containsEntry("repeat_pattern", "daily").containsEntry("notification_type", "push");
        }

        @Test void clarificationWithoutEnvelopeUsesQuestion() {
            Map<String, Object> out = parser.parseReminder("{\"needs_clarification\":true,\"clarification_question\":\"What time?\"}");
            assertThat(out).containsEntry("status", "needs_clarification").containsEntry("question", "What time?");
            Map<String, Object> camel = parser.parseReminder("{\"needsClarification\":true}");
            assertThat(camel.get("question")).isEqualTo("Could you clarify the reminder?");
        }

        @Test void envelopeKeepsStatusAndQuestion() {
            Map<String, Object> out = parser.parseReminder(
                    "{\"status\":\"past_time\",\"question\":\"Tomorrow?\",\"draft\":{\"title\":\"x\",\"due\":\"2026-11-09T06:00\"}}");
            assertThat(out).containsEntry("status", "past_time").containsEntry("question", "Tomorrow?");
            assertThat(parser.parseReminder("{\"status\":\"needs_clarification\",\"draft\":null}").get("draft")).isNull();
        }

        @ParameterizedTest
        @ValueSource(strings = {
                "{\"due\":\"2026-11-09T09:00\"}",                 // no title
                "{\"title\":\"   \",\"due\":\"2026-11-09T09:00\"}",// blank title
                "{\"title\":\"Call\"}",                          // no due
                "{\"status\":\"ok\",\"draft\":\"oops\"}",        // draft not an object
                "not json at all"})
        void incompleteDraftsAreRejected(String text) {
            assertThatThrownBy(() -> parser.parseReminder(text)).isInstanceOf(ResponseParser.ParseError.class);
        }
    }

    @Nested class Prioritize {
        @Test void permutationAccepted() {
            assertThat(parser.parsePrioritize("{\"order\":[3,1,2]}", List.of(1, 2, 3)))
                    .containsEntry("order", List.of(3, 1, 2)).containsEntry("reasoning", "");
        }

        @ParameterizedTest
        @ValueSource(strings = {"{\"order\":[1,2]}", "{\"order\":[1,2,3,4]}", "{\"order\":[1,1,2]}",
                "{\"order\":\"1,2,3\"}", "{\"order\":[1,2,9]}", "[]"})
        void nonPermutationsRejected(String text) {
            assertThatThrownBy(() -> parser.parsePrioritize(text, List.of(1, 2, 3))).isInstanceOf(ResponseParser.ParseError.class);
        }
    }

    @Nested class Recommendations {
        @Test void itemsGetDefaultsAndTypedChanges() {
            List<Map<String, Object>> items = parser.parseRecommendations(
                    "{\"items\":[{\"change\":{\"checkin_delay_minutes\":10,\"enabled\":true,\"channels\":[\"sms\",\"call\"],\"x\":null,\"name\":\"n\"}},{}]}");
            assertThat(items).hasSize(2);
            assertThat(items.get(0)).containsEntry("type", "general").containsEntry("title", "Suggestion");
            @SuppressWarnings("unchecked")
            Map<String, Object> change = (Map<String, Object>) items.get(0).get("change");
            assertThat(change).containsEntry("checkin_delay_minutes", 10).containsEntry("enabled", true)
                    .containsEntry("channels", List.of("sms", "call")).containsEntry("x", null).containsEntry("name", "n");
            assertThat((Map<?, ?>) items.get(1).get("change")).isEmpty();
        }

        @Test void itemsMustBeArray() {
            assertThatThrownBy(() -> parser.parseRecommendations("{\"items\":{}}")).isInstanceOf(ResponseParser.ParseError.class);
            assertThatThrownBy(() -> parser.parseRecommendations("nope")).isInstanceOf(ResponseParser.ParseError.class);
        }
    }

    // ------------------------------------------------------------------ LLMClient (Strategy routing + retry)

    /** Provider double: fails the first {@code failures} calls, then answers. */
    static final class FlakyProvider implements LLMProvider {
        final String name; int failures; int calls; boolean vision;
        FlakyProvider(String name, int failures) { this.name = name; this.failures = failures; }
        @Override public String getName() { return name; }
        @Override public String getModel() { return name + "-model"; }
        @Override public String complete(String prompt, String system) {
            calls++;
            if (failures-- > 0) throw new LLMProviderError(name + " down");
            return "ok:" + prompt;
        }
        @Override public boolean supportsVision() { return vision; }
        @Override public String completeWithImage(String p, String s, byte[] img, String type) {
            calls++;
            if (failures-- > 0) throw new LLMProviderError("vision down");
            return "saw " + img.length + " bytes as " + type;
        }
    }

    private LLMClient client(FlakyProvider p, String route) {
        Map<String, LLMProvider> providers = new LinkedHashMap<>();
        providers.put("mock", new MockProvider("normal"));
        providers.put(p.name, p);
        return new LLMClient(providers, Map.of("escalation", route, "chat", route, "vision", route), 1);
    }

    @Test void routesTaskToConfiguredProviderAndLabelsResponse() {
        FlakyProvider claude = new FlakyProvider("claude", 0);
        LLMResponse r = client(claude, "CLAUDE").sendRequest("hi", "escalation", "sys");
        assertThat(r.text()).isEqualTo("ok:hi");
        assertThat(r.decidedBy()).isEqualTo("llm:claude");
        assertThat(r.model()).isEqualTo("claude-model");
    }

    @Test void unknownOrUnconfiguredRouteUsesMock() {
        LLMClient c = client(new FlakyProvider("claude", 0), "openai");
        assertThat(c.providerFor("escalation").getName()).isEqualTo("mock");
        assertThat(c.providerFor("not-a-task").getName()).isEqualTo("mock");
        assertThat(c.getMock()).isNotNull();
        assertThat(c.getRouting()).containsEntry("chat", "openai");
    }

    @Test void retriesOnceThenSucceeds() {
        FlakyProvider p = new FlakyProvider("claude", 1);
        assertThat(client(p, "claude").sendRequest("x", "escalation", null).text()).isEqualTo("ok:x");
        assertThat(p.calls).isEqualTo(2);
    }

    @Test void givesUpAfterRetryWithCause() {
        FlakyProvider p = new FlakyProvider("claude", 5);
        assertThatThrownBy(() -> client(p, "claude").sendRequest("x", "escalation", null))
                .isInstanceOf(LLMProviderError.class).hasMessageContaining("LLM unavailable").hasMessageContaining("claude down");
        assertThat(p.calls).isEqualTo(2);
        FlakyProvider q = new FlakyProvider("claude", 5);
        assertThatThrownBy(() -> client(q, "claude").sendChat(List.of(Map.of("role", "user", "content", "hi")), null))
                .hasMessageContaining("LLM chat unavailable");
    }

    @Test void chatUsesDefaultCompleteChatWithLastUserTurn() {
        FlakyProvider p = new FlakyProvider("openai", 0);
        LLMResponse r = client(p, "openai").sendChat(List.of(
                Map.of("role", "user", "content", "first"),
                Map.of("role", "assistant", "content", "reply"),
                Map.of("role", "user", "content", "second")), "sys");
        assertThat(r.text()).isEqualTo("ok:second");
    }

    @Test void visionNeedsCapableProvider() {
        FlakyProvider plain = new FlakyProvider("openai", 0);
        assertThatThrownBy(() -> client(plain, "openai").sendVision("p", "s", new byte[3], "image/png"))
                .isInstanceOf(LLMProviderError.class).hasMessageContaining("No vision-capable LLM");
        LLMProvider basic = new MockProvider("normal");
        assertThat(basic.supportsVision()).isFalse();
        assertThatThrownBy(() -> basic.completeWithImage("p", "s", new byte[1], "image/png"))
                .hasMessageContaining("does not support image input");

        FlakyProvider eyes = new FlakyProvider("claude", 1);
        eyes.vision = true;
        assertThat(client(eyes, "claude").sendVision("p", "s", new byte[3], "image/png").text()).isEqualTo("saw 3 bytes as image/png");
        FlakyProvider blind = new FlakyProvider("claude", 9);
        blind.vision = true;
        assertThatThrownBy(() -> client(blind, "claude").sendVision("p", "s", new byte[1], "image/jpeg"))
                .hasMessageContaining("LLM vision unavailable");
    }

    @Test void providerLabelIncludesModelWhenPresent() {
        assertThat(new MockProvider(null).label()).isEqualTo("mock:riseup-mock-1");
        LLMProvider noModel = new LLMProvider() {
            public String getName() { return "x"; }
            public String getModel() { return " "; }
            public String complete(String p, String s) { return ""; }
        };
        assertThat(noModel.label()).isEqualTo("x");
        assertThat(noModel.completeChat(null, null)).isEmpty();
    }

    // ------------------------------------------------------------------ PromptBuilder

    @Test void promptsCarryTaskTypeContextAndSchema() {
        PromptBuilder pb = new PromptBuilder();
        String p = pb.buildPrioritizePrompt(Map.of("reminders", List.of()));
        assertThat(p).startsWith("TASK_TYPE: prioritize\nCONTEXT_JSON: {\"reminders\":[]}\nTASK:").contains("exactly once");
        assertThat(pb.buildParsePrompt(Map.of("text", "x"))).contains("TASK_TYPE: parse_reminder").contains("needs_clarification");
        assertThat(pb.buildRecommendPrompt(Map.of())).contains("Do not disable all escalation channels");
        assertThat(pb.buildEscalationPrompt(Map.of())).contains("TASK_TYPE: escalation");
        assertThat(pb.chatSystem("KB TEXT", "Sunday 2026-11-08 07:00 (America/Toronto)"))
                .contains("Sunday 2026-11-08 07:00").contains("KB TEXT").contains("create_alarm");
        assertThat(pb.chatSystem(null, null)).contains("is unknown.");
    }

    /** Stage 3 KUMA findings (Cases 06, 08, 10 and 01/06 follow-ups): rules the chat agent must be given. */
    @Test void chatSystemPromptCarriesTheConfirmableProposalRules() {
        String p = new PromptBuilder().chatSystem("KB", "Wednesday 2026-12-02 09:00 (America/Toronto)");
        // P1: every new or changed proposal must end with the tool JSON, otherwise "yes" has nothing to confirm
        assertThat(p).contains("Every time you propose a new alarm or reminder, or change a proposal")
                .contains("end that reply with the complete tool JSON");
        // P1: propose with defaults instead of asking for optional details the user did not mention
        assertThat(p).contains("do not ask for optional details")
                .contains("the user's time zone is already known");
        // one pending action at a time
        assertThat(p).contains("one action at a time");
        // P2: app-confirmed saves in the conversation are facts
        assertThat(p).contains("Assistant messages that start with \"Saved.\"");
        // saved items cannot be edited from chat (Case 09)
        assertThat(p).contains("cannot edit, delete or cancel saved alarms or reminders");
    }

    // ------------------------------------------------------------------ MockProvider (offline fallback "LLM")

    @Nested class Mock {
        private final PromptBuilder pb = new PromptBuilder();

        @Test void escalationPrefersBestHistoryAndAvoidsEmergencyContact() {
            Map<String, Object> ctx = Map.of(
                    "available_methods", List.of("emergency_contact", "call", "sms"),
                    "escalation_order", List.of("call", "sms", "emergency_contact"),
                    "escalation_stats", Map.of("sms", Map.of("attempts", 4, "success_rate", 0.9),
                            "call", Map.of("attempts", 4, "success_rate", 0.2)));
            ResponseParser.DecisionDto d = parser.parseDecision(new MockProvider("normal").complete(pb.buildEscalationPrompt(ctx), null),
                    List.of("emergency_contact", "call", "sms"));
            assertThat(d.method()).isEqualTo("sms");
            assertThat(d.reasoning()).contains("90%").contains("4 attempts");
            assertThat(d.confidence()).isEqualTo(0.95);
            assertThat(d.fallback()).isEqualTo("call");
        }

        @Test void escalationWithoutHistoryFollowsPreferredOrder() {
            Map<String, Object> ctx = Map.of("available_methods", List.of("sms", "call"), "escalation_order", List.of("call", "sms"));
            ResponseParser.DecisionDto d = parser.parseDecision(new MockProvider("normal").complete(pb.buildEscalationPrompt(ctx), null),
                    List.of("sms", "call"));
            assertThat(d.method()).isEqualTo("call");
            assertThat(d.confidence()).isEqualTo(0.55);
        }

        @Test void failureModesSimulateBadLlms() {
            assertThatThrownBy(() -> new MockProvider("error").complete("x", null)).isInstanceOf(LLMProviderError.class);
            assertThatThrownBy(() -> new MockProvider("error").completeChat(List.of(), null)).isInstanceOf(LLMProviderError.class);
            assertThat(new MockProvider("invalid_json").complete("x", null)).doesNotContain("{");
            String bad = new MockProvider("disabled_method").complete(
                    pb.buildEscalationPrompt(Map.of("available_methods", List.of("sms"))), null);
            assertThatThrownBy(() -> parser.parseDecision(bad, List.of("sms"))).isInstanceOf(ResponseParser.ParseError.class);
            String pigeon = new MockProvider("disabled_method").complete(
                    pb.buildEscalationPrompt(Map.of("available_methods", List.of("call", "sms", "alexa", "emergency_contact"))), null);
            assertThat(pigeon).contains("carrier_pigeon");
        }

        @Test void prioritizeOrdersByPriorityThenDue() {
            List<Map<String, Object>> rem = List.of(
                    Map.of("id", 1, "title", "Laundry", "priority", "low", "due_at", "2026-11-09T08:00"),
                    Map.of("id", 2, "title", "Rent", "priority", "critical", "due_at", "2026-11-09T12:00"),
                    Map.of("id", 3, "title", "Email", "priority", "high", "due_at", "2026-11-09T09:00"),
                    Map.of("id", 4, "title", "Call", "priority", "high", "due_at", "2026-11-09T07:00"));
            Map<String, Object> out = parser.parsePrioritize(
                    new MockProvider("normal").complete(pb.buildPrioritizePrompt(Map.of("reminders", rem)), null), List.of(1, 2, 3, 4));
            assertThat(out.get("order")).isEqualTo(List.of(2, 4, 3, 1));
            assertThat(out.get("reasoning").toString()).contains("'Rent' goes first");
            assertThat(new MockProvider("normal").complete(pb.buildPrioritizePrompt(Map.of()), null)).contains("No reminders");
        }

        @Test void recommendationsAndUnknownTasks() {
            assertThat(parser.parseRecommendations(new MockProvider("normal").complete(pb.buildRecommendPrompt(Map.of()), null)))
                    .extracting(m -> m.get("type")).containsExactly("enable_sms");
            assertThat(new MockProvider("normal").complete("no task header", null)).contains("unknown task");
        }

        @ParameterizedTest
        @CsvSource(delimiter = '|', value = {
                "what happens if I ignore the alarm?|escalation agent",
                "how do I add an event?|Tasks & Events",
                "make the math challenge harder|Alarm challenges",
                "change my tone|Sounds are grouped",
                "hello|RiseUp Agent (mock mode)"})
        void chatAnswersByTopic(String question, String expected) {
            MockProvider m = new MockProvider("normal");
            assertThat(m.completeChat(List.of(Map.of("role", "user", "content", question)), null)).contains(expected);
            assertThat(m.calls).containsExactly("chat:1");
        }

        @Test void chatWithNoMessagesStillAnswers() {
            assertThat(new MockProvider("normal").completeChat(null, null)).contains("mock mode");
        }
    }

    // ------------------------------------------------------------------ MockNlp (rule-based reminder parsing)

    @Nested class RuleBasedNlp {
        private static final String NOW = "2026-11-07T14:20"; // Saturday afternoon

        @SuppressWarnings("unchecked")
        private Map<String, Object> draftOf(String text) {
            Map<String, Object> out = MockNlp.parseReminderText(text, NOW);
            assertThat(out.get("status")).as(text).isIn("ok", "past_time");
            return (Map<String, Object>) out.get("draft");
        }

        @ParameterizedTest(name = "\"{0}\" -> {1}")
        @CsvSource(delimiter = '|', value = {
                "remind me to call mom tomorrow at 9am|2026-11-08T09:00:00",
                "call mom tomorrow at 9 p.m.|2026-11-08T21:00:00",
                "pay rent tomorrow at 12am|2026-11-08T00:00:00",
                "lunch tomorrow at noon|2026-11-08T12:00:00",
                "stretch in 30 minutes|2026-11-07T14:50:00",
                "check oven in 2 hours|2026-11-07T16:20:00",
                "meeting on monday at 10:30|2026-11-09T10:30:00",
                "gym saturday at 6pm|2026-11-14T18:00:00",
                "dentist 2026-12-01 at 8:15am|2026-12-01T08:15:00",
                "take pill at 8am|2026-11-08T08:00:00",
                "water plants at 18:30|2026-11-07T18:30:00"})
        void resolvesDates(String text, String due) {
            assertThat(draftOf(text).get("due")).isEqualTo(due);
        }

        @ParameterizedTest(name = "\"{0}\" -> {1}")
        @CsvSource(delimiter = '|', value = {
                "remind me to call mom tomorrow at 9am|Call mom|personal",
                "stretch in 30 minutes|Stretch|other",
                "team meeting on monday at 10:30|Team meeting|work",
                "take medicine at 8am|Take medicine|health",
                "remind me tomorrow at 9am|Reminder|other"})
        void titleDropsTimePhrasesAndCategoryIsGuessed(String text, String title, String category) {
            Map<String, Object> d = draftOf(text);
            assertThat(d.get("title")).isEqualTo(title);
            assertThat(d.get("category")).isEqualTo(category);
        }

        @Test void missingTimeAsksQuestion() {
            assertThat(MockNlp.parseReminderText("call mom tomorrow", NOW))
                    .containsEntry("status", "needs_clarification").containsEntry("question", "What time should I remind you?");
            assertThat(MockNlp.parseReminderText("call mom", NOW))
                    .containsEntry("question", "When should I remind you?");
            assertThat(MockNlp.parseReminderText("call mom at 13pm", NOW)).containsEntry("status", "needs_clarification");
        }

        @Test void explicitPastDateIsFlagged() {
            assertThat(MockNlp.parseReminderText("file taxes 2026-01-01 at 9am", NOW).get("status")).isEqualTo("past_time");
        }

        @Test void blankNowUsesSystemClock() {
            assertThat(MockNlp.parseReminderText("stretch in 5 minutes", "").get("status")).isEqualTo("ok");
            assertThat(MockNlp.parseReminderText("stretch in 5 minutes", null).get("status")).isEqualTo("ok");
        }
    }
}
