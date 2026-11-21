package com.riseup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.riseup.insights.LearningService;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;

/** F11 behavioural learning: logs → UserProfile statistics that F04/F09/F13 read. */
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class LearningServiceTest extends TestSupport {
    @Autowired LearningService learning;

    private JsonNode profile() throws Exception {
        mvc.perform(post("/api/profile/recompute")).andExpect(status().isOk());
        return getJson("/api/profile");
    }

    private void verify(int alarmId, Map<String, Object> answer) throws Exception {
        mvc.perform(post("/api/alarms/" + alarmId + "/verify").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(answer))).andExpect(status().isOk());
    }

    @Test
    void newUserHasInsufficientData() throws Exception {
        JsonNode p = profile();
        assertThat(p.get("data_status").asText()).isEqualTo("insufficient");
        assertThat(p.at("/verification_stats/verified").asInt()).isZero();
        assertThat(p.get("escalation_stats")).isEmpty();
    }

    @Test
    void wakeHourIsLearnedInTheUsersLocalTime() throws Exception {
        // START is 06:00 in America/Toronto; the 07:00 alarm rings an hour later and is solved at 07:00 local
        int id = createAlarm(Map.of("time", "07:00", "repeat_pattern", "daily")).get("id").asInt();
        advanceMinutes(60);
        verify(id, solveChallenge(id));
        JsonNode p = profile();
        assertThat(p.at("/verification_stats/verified").asInt()).isEqualTo(1);
        assertThat(p.at("/verification_stats/triggered").asInt()).isEqualTo(1);
        assertThat(p.at("/alarm_patterns/typical_wake_hour").asInt()).isEqualTo(7);
        assertThat(p.at("/alarm_patterns/wake_hour_histogram/7").asInt()).isEqualTo(1);
    }

    @Test
    void failedAttemptsAndMissedAlarmsAreCounted() throws Exception {
        int id = createAlarm().get("id").asInt();
        mvc.perform(post("/api/alarms/" + id + "/trigger")).andExpect(status().isOk());
        verify(id, wrongAnswer(id));
        verify(id, wrongAnswer(id));
        advanceSeconds(121);                                     // verification timeout → escalation
        JsonNode p = profile();
        assertThat(p.at("/verification_stats/failed_attempts").asInt()).isEqualTo(2);
        assertThat(p.at("/verification_stats/missed").asInt()).isGreaterThanOrEqualTo(1);
        assertThat(p.get("escalation_stats").size()).isGreaterThanOrEqualTo(1);
    }

    @Test
    void escalationSuccessRateReflectsAcknowledgements() throws Exception {
        int id = createAlarm().get("id").asInt();
        ringAndTimeout(id);
        mvc.perform(post("/api/escalations/acknowledge").contentType(MediaType.APPLICATION_JSON).content("{\"via\":\"cli\"}"))
                .andExpect(status().isOk());
        JsonNode stats = profile().get("escalation_stats");
        String method = stats.fieldNames().next();
        assertThat(stats.at("/" + method + "/attempts").asInt()).as(getJson("/api/escalations").toString()).isEqualTo(1);
        assertThat(stats.at("/" + method + "/successes").asInt()).isEqualTo(1);
        assertThat(stats.at("/" + method + "/success_rate").asDouble()).isEqualTo(1.0);
    }

    @Test
    void completionRatesPerCategoryAndReadyAfterEnoughSignal() throws Exception {
        for (int i = 0; i < 3; i++) {
            Map<String, Object> b = new LinkedHashMap<>();
            b.put("title", "Gym " + i);
            b.put("due", "2026-10-20T0" + (7 + i) + ":00:00");
            b.put("category", "health");
            JsonNode r = json(mvc.perform(post("/api/reminders").contentType(MediaType.APPLICATION_JSON)
                    .content(mapper.writeValueAsString(b))).andExpect(status().isCreated()).andReturn());
            if (i < 2) mvc.perform(post("/api/reminders/" + r.get("id").asInt() + "/complete")).andExpect(status().isOk());
        }
        JsonNode health = profile().at("/task_completion_rates/health");
        assertThat(health.get("completed").asInt()).isEqualTo(2);
        assertThat(health.get("completion_rate").asDouble()).isBetween(0.0, 1.0);

        for (int i = 0; i < 3; i++) {
            int id = createAlarm(Map.of("time", "0" + (7 + i) + ":30")).get("id").asInt();
            mvc.perform(post("/api/alarms/" + id + "/trigger")).andExpect(status().isOk());
            verify(id, solveChallenge(id));
        }
        assertThat(profile().get("data_status").asText()).isEqualTo("ready");
    }

    @Test
    void nightlyRecomputeCoversEveryUser() {
        learning.recomputeAllUsers();
        assertThat(learning.analyzeBehavior(1).getDataStatus()).isEqualTo("insufficient");
    }
}
