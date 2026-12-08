package com.riseup.reminder;

import com.riseup.ai.LLMClient;
import com.riseup.ai.LLMProvider;
import com.riseup.ai.LLMProviderError;
import com.riseup.ai.LLMResponse;
import com.riseup.ai.MockProvider;
import com.riseup.domain.ReminderEntity;
import com.riseup.domain.UserEntity;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** F07 natural-language parsing and F09 prioritisation: LLM result is validated, otherwise rules decide. */
class AiWithFallbackTest {
    private static final LocalDateTime NOW_UTC = LocalDateTime.of(2026, 11, 7, 19, 20); // 14:20 Toronto

    private static LLMClient llmRoutedTo(String providerName) {
        LLMClient llm = mock(LLMClient.class);
        LLMProvider p = providerName.equals("mock") ? new MockProvider("normal") : mock(LLMProvider.class);
        if (!providerName.equals("mock")) when(p.getName()).thenReturn(providerName);
        when(llm.providerFor(anyString())).thenReturn(p);
        return llm;
    }

    private static UserEntity toronto() {
        UserEntity u = new UserEntity();
        u.setTimezone("America/Toronto");
        return u;
    }

    @Nested class NaturalLanguage {
        @Test void mockRouteUsesRulesInUsersLocalTime() {
            Map<String, Object> out = new NlParser(llmRoutedTo("mock")).parse("call mom tomorrow at 9am", toronto(), NOW_UTC);
            assertThat(out).containsEntry("status", "ok").containsEntry("decided_by", "mock").containsEntry("fallback_used", false);
            @SuppressWarnings("unchecked")
            Map<String, Object> draft = (Map<String, Object>) out.get("draft");
            assertThat(draft.get("due")).isEqualTo("2026-11-08T09:00:00");
        }

        @Test void validLlmJsonIsUsed() {
            LLMClient llm = llmRoutedTo("openai");
            when(llm.sendRequest(anyString(), eq("parse"), anyString())).thenReturn(new LLMResponse(
                    "{\"status\":\"ok\",\"draft\":{\"title\":\"Dentist\",\"due\":\"2026-11-10T08:15:00\",\"priority\":\"high\"}}",
                    "llm:openai", "gpt-6-luna"));
            Map<String, Object> out = new NlParser(llm).parse("dentist tuesday 8:15", toronto(), NOW_UTC);
            assertThat(out).containsEntry("decided_by", "llm:openai").containsEntry("fallback_used", false);
        }

        @Test void malformedLlmOutputIsRetriedThenRulesTakeOver() {
            LLMClient llm = llmRoutedTo("openai");
            when(llm.sendRequest(anyString(), eq("parse"), anyString()))
                    .thenReturn(new LLMResponse("{\"title\":\"\"}", "llm:openai", "m"));      // title missing → invalid
            Map<String, Object> out = new NlParser(llm).parse("stretch in 30 minutes", toronto(), NOW_UTC);
            verify(llm, times(2)).sendRequest(anyString(), eq("parse"), anyString());
            assertThat(out).containsEntry("decided_by", "rules").containsEntry("fallback_used", true).containsEntry("status", "ok");
            assertThat(out.get("fallback_reason").toString()).contains("title required");
        }

        @Test void outageFallsBackToRules() {
            LLMClient llm = llmRoutedTo("openai");
            when(llm.sendRequest(anyString(), eq("parse"), anyString())).thenThrow(new LLMProviderError("down"));
            Map<String, Object> out = new NlParser(llm).parse("call mom", toronto(), NOW_UTC);
            assertThat(out).containsEntry("decided_by", "rules").containsEntry("status", "needs_clarification");
        }

        @Test void unexpectedErrorStopsRetrying() {
            LLMClient llm = llmRoutedTo("openai");
            when(llm.sendRequest(anyString(), eq("parse"), anyString())).thenThrow(new IllegalStateException("boom"));
            Map<String, Object> out = new NlParser(llm).parse("call mom at 6pm", toronto(), NOW_UTC);
            verify(llm, times(1)).sendRequest(anyString(), eq("parse"), anyString());
            assertThat(out).containsEntry("fallback_used", true);
        }
    }

    @Nested class Prioritization {
        private ReminderEntity r(int id, String title, String priority, int hour) {
            ReminderEntity e = new ReminderEntity();
            e.setId(id); e.setTitle(title); e.setPriority(priority);
            e.setDueAt(LocalDateTime.of(2026, 11, 7, hour, 0));
            return e;
        }

        private final List<ReminderEntity> due = List.of(r(1, "Laundry", "low", 9), r(2, "Rent", "critical", 12),
                r(3, "Email", "high", 10), r(4, "Call", "high", 8));

        @Test void singleOrEmptyListNeverCallsLlm() {
            LLMClient llm = llmRoutedTo("claude");
            ReminderPrioritizer p = new ReminderPrioritizer(llm);
            assertThat(p.prioritize(List.of(), null, NOW_UTC, "UTC").reasoning()).isEqualTo("No reminders due");
            assertThat(p.prioritize(List.of(due.get(0)), null, NOW_UTC, "UTC").order()).containsExactly(1);
            verify(llm, times(0)).sendRequest(anyString(), anyString(), anyString());
        }

        @Test void llmPermutationIsAccepted() {
            LLMClient llm = llmRoutedTo("claude");
            when(llm.sendRequest(anyString(), eq("prioritize"), anyString()))
                    .thenReturn(new LLMResponse("{\"order\":[3,2,4,1],\"reasoning\":\"email blocks rent\"}", "llm:claude", "m"));
            ReminderPrioritizer.Result res = new ReminderPrioritizer(llm).prioritize(due, null, NOW_UTC, "UTC");
            assertThat(res.order()).containsExactly(3, 2, 4, 1);
            assertThat(res.decidedBy()).isEqualTo("llm:claude");
            assertThat(res.fallbackUsed()).isFalse();
        }

        @Test void llmThatDropsOrInventsIdsIsRejected() {
            LLMClient llm = llmRoutedTo("claude");
            when(llm.sendRequest(anyString(), eq("prioritize"), anyString()))
                    .thenReturn(new LLMResponse("{\"order\":[2,3,99]}", "llm:claude", "m"));
            ReminderPrioritizer.Result res = new ReminderPrioritizer(llm).prioritize(due, null, NOW_UTC, "UTC");
            assertThat(res.order()).containsExactly(2, 4, 3, 1);                       // priority, then due time
            assertThat(res.decidedBy()).isEqualTo("rules");
            assertThat(res.fallbackUsed()).isTrue();
            assertThat(res.reasoning()).contains("'Rent' goes first").contains("LLM unavailable");
        }

        @Test void outageUsesRuleOrder() {
            LLMClient llm = llmRoutedTo("claude");
            when(llm.sendRequest(anyString(), eq("prioritize"), anyString())).thenThrow(new LLMProviderError("timeout"));
            ReminderPrioritizer.Result res = new ReminderPrioritizer(llm).prioritize(due, null, NOW_UTC, "UTC");
            assertThat(res.order()).containsExactly(2, 4, 3, 1);
            assertThat(res.fallbackUsed()).isTrue();
        }

        @Test void mockRouteExercisesWireFormat() {
            LLMClient real = new LLMClient(Map.of("mock", new MockProvider("normal")), Map.of("prioritize", "mock"), 0);
            ReminderPrioritizer.Result res = new ReminderPrioritizer(real).prioritize(due, null, NOW_UTC, "UTC");
            assertThat(res.order()).containsExactly(2, 4, 3, 1);
            assertThat(res.decidedBy()).isEqualTo("llm:mock");
        }
    }
}
