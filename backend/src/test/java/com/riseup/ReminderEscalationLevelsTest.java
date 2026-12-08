package com.riseup;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.riseup.domain.ReminderEntity;
import com.riseup.repository.ReminderRepository;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;

/**
 * F10 — an unanswered reminder is re-sent at +5 min and +15 min after the first notification and
 * marked missed at +25 min (Stage 1 spec, RISEUP config defaults 5 / 15 / 25).
 */
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class ReminderEscalationLevelsTest extends TestSupport {
    @Autowired ReminderRepository reminders;

    private int create(String due, String repeat) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("title", "Take meds");
        body.put("due", due);
        body.put("priority", "high");
        body.put("category", "health");
        body.put("repeat_pattern", repeat);
        JsonNode r = json(mvc.perform(post("/api/reminders").contentType(MediaType.APPLICATION_JSON)
                .content(mapper.writeValueAsString(body))).andExpect(status().isCreated()).andReturn());
        return r.get("id").asInt();
    }

    private ReminderEntity load(int id) {
        return reminders.findById(id).orElseThrow();
    }

    /** Steps the clock minute by minute until the predicate holds; returns the minutes elapsed. */
    private int minutesUntil(int id, java.util.function.Predicate<ReminderEntity> done, int max) {
        for (int m = 0; m <= max; m++) {
            if (done.test(load(id))) return m;
            advanceMinutes(1);
        }
        throw new AssertionError("condition not reached within " + max + " minutes; state=" + load(id).getStatus());
    }

    @Test
    void unansweredReminderEscalatesAtFiveAndFifteenMinutesThenIsMissed() throws Exception {
        int id = create("2026-10-20T09:00:00", "none");
        minutesUntil(id, r -> r.getEscalationLevel() == 1, 60 * 30);           // primary notification
        assertThat(load(id).getStatus()).isEqualTo("notifying");

        int toSecond = minutesUntil(id, r -> r.getEscalationLevel() == 2, 60);
        int toThird = minutesUntil(id, r -> r.getEscalationLevel() == 3, 60);
        int toMissed = minutesUntil(id, r -> "missed".equals(r.getStatus()), 60);

        assertThat(toSecond).as("escalation reminder after primary").isEqualTo(5);
        assertThat(toSecond + toThird).as("final reminder after primary").isEqualTo(15);
        assertThat(toSecond + toThird + toMissed).as("missed after primary").isEqualTo(25);
    }

    @Test
    void completingStopsTheSequence() throws Exception {
        int id = create("2026-10-20T09:00:00", "none");
        minutesUntil(id, r -> r.getEscalationLevel() == 1, 60 * 30);
        mvc.perform(post("/api/reminders/" + id + "/complete")).andExpect(status().isOk());
        advanceMinutes(60);
        ReminderEntity r = load(id);
        assertThat(r.getStatus()).isEqualTo("completed");
        assertThat(r.getEscalationLevel()).isEqualTo(1);
    }

    @Test
    void missedDailyReminderSpawnsTomorrowsOccurrence() throws Exception {
        int id = create("2026-10-20T09:00:00", "daily");
        long before = reminders.count();
        minutesUntil(id, r -> "missed".equals(r.getStatus()), 60 * 31);
        assertThat(reminders.count()).isEqualTo(before + 1);
        ReminderEntity next = reminders.findAll().stream().filter(r -> r.getId() != id).findFirst().orElseThrow();
        assertThat(next.getTitle()).isEqualTo("Take meds");
        assertThat(next.getDueAt()).isEqualTo(load(id).getDueAt().plusDays(1));
        assertThat(next.getStatus()).isEqualTo("scheduled");
    }

    @Test
    void snoozeMovesDueTimeAndRestartsLevels() throws Exception {
        int id = create("2026-10-20T09:00:00", "none");
        minutesUntil(id, r -> r.getEscalationLevel() == 1, 60 * 30);
        var due = load(id).getDueAt();
        mvc.perform(post("/api/reminders/" + id + "/snooze").contentType(MediaType.APPLICATION_JSON).content("{\"minutes\":10}"))
                .andExpect(status().isOk());
        ReminderEntity r = load(id);
        assertThat(r.getSnoozeCount()).isEqualTo(1);
        assertThat(r.getDueAt()).isAfter(due);
        assertThat(r.getEscalationLevel()).isZero();
        int toNotify = minutesUntil(id, x -> x.getEscalationLevel() == 1, 30);
        assertThat(toNotify).isEqualTo(10);
    }
}
