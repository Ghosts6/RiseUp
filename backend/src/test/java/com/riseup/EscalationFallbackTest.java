package com.riseup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * F04 robustness: whatever the LLM does (outage, prose instead of JSON, a channel the user disabled),
 * the engine still picks a valid, enabled channel and records that the rule ladder decided.
 */
abstract class EscalationFallbackSupport extends TestSupport {
    JsonNode firstAttempt() throws Exception {
        int id = createAlarm().get("id").asInt();
        ringAndTimeout(id);
        JsonNode state = getJson("/api/alarms/" + id + "/escalation");
        assertThat(state.get("attempts")).isNotEmpty();
        return state.get("attempts").get(0);
    }

    void prefs(Map<String, Object> body) throws Exception {
        mvc.perform(patch("/api/prefs").contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsString(body)))
                .andExpect(status().isOk());
    }

    static void assertRuleLadderDecided(JsonNode attempt) {
        assertThat(attempt.get("fallback_used").asBoolean()).isTrue();
        assertThat(attempt.get("decided_by").asText()).isEqualTo("fallback");
        assertThat(attempt.get("method").asText()).isIn("call", "sms", "alexa", "push", "emergency_contact");
    }
}

@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
@TestPropertySource(properties = "riseup.mock-llm-mode=error")
class EscalationWhenLlmIsDownTest extends EscalationFallbackSupport {
    @Test void ruleLadderPicksTheChannel() throws Exception {
        JsonNode a = firstAttempt();
        assertRuleLadderDecided(a);
        assertThat(a.get("reasoning").asText()).contains("LLM unavailable");
    }
}

@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
@TestPropertySource(properties = "riseup.mock-llm-mode=invalid_json")
class EscalationWhenLlmReturnsProseTest extends EscalationFallbackSupport {
    @Test void unparsableReplyFallsBackAfterRetry() throws Exception {
        JsonNode a = firstAttempt();
        assertRuleLadderDecided(a);
        assertThat(a.get("reasoning").asText()).contains("No JSON object found");
    }
}

@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
@TestPropertySource(properties = "riseup.mock-llm-mode=disabled_method")
class EscalationWhenLlmPicksDisabledChannelTest extends EscalationFallbackSupport {
    @Test void disabledChannelIsNeverUsed() throws Exception {
        prefs(Map.of("enabled_channels", List.of("sms", "push")));
        JsonNode a = firstAttempt();
        assertRuleLadderDecided(a);
        assertThat(a.get("method").asText()).isIn("sms", "push");
        assertThat(a.get("reasoning").asText()).contains("not in available_methods");
    }
}

@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class EscalationPolicyTest extends EscalationFallbackSupport {
    @Test void quietHoursSkipIntrusiveChannels() throws Exception {
        // now is 06:00 local, inside 22:00-07:00 quiet hours: call/sms/emergency contact are not allowed
        prefs(Map.of("quiet_hours_start", "22:00", "quiet_hours_end", "07:00",
                "enabled_channels", List.of("call", "sms", "push"), "phone", "+14165550123"));
        assertThat(firstAttempt().get("method").asText()).isEqualTo("push");
    }

    @Test void noUsableChannelMarksAlarmMissedWithReason() throws Exception {
        prefs(Map.of("enabled_channels", List.of()));
        int id = createAlarm().get("id").asInt();
        ringAndTimeout(id);
        assertThat(getJson("/api/alarms/" + id).get("status").asText()).isEqualTo("missed");
        JsonNode log = getJson("/api/escalations").get(0);
        assertThat(log.get("status").asText()).isEqualTo("skipped");
        assertThat(log.get("method").isNull()).isTrue();
    }

    @Test void callWithoutPhoneIsSkippedInFavourOfReadyChannel() throws Exception {
        prefs(Map.of("enabled_channels", List.of("call", "alexa"), "escalation_order", List.of("call", "alexa"), "phone", ""));
        assertThat(firstAttempt().get("method").asText()).isEqualTo("alexa");
    }
}
