package com.riseup.gui.model;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class LiveEventTest {
    private final ObjectMapper m = new ObjectMapper();

    @Test void ringingAndCheckinDetection() throws Exception {
        LiveEvent ringing = LiveEvent.from(m.readTree("{\"type\":\"status\",\"subject_type\":\"alarm\",\"subject_id\":3,\"status\":\"ringing\",\"title\":\"Work\",\"at\":\"07:00\"}"));
        assertThat(ringing.isRingingAlarm()).isTrue();
        assertThat(ringing.displayLine()).isEqualTo("Work · 07:00");
        assertThat(LiveEvent.from(m.readTree("{\"subject_type\":\"alarm\",\"status\":\"escalating\"}")).isRingingAlarm()).isTrue();
        assertThat(LiveEvent.from(m.readTree("{\"subject_type\":\"reminder\",\"status\":\"ringing\"}")).isRingingAlarm()).isFalse();
        assertThat(LiveEvent.from(m.readTree("{\"subject_type\":\"alarm\",\"status\":\"awaiting_checkin\"}")).isCheckIn()).isTrue();
    }

    @Test void eventFieldIsUsedWhenStatusMissingAndNullIsSafe() throws Exception {
        LiveEvent e = LiveEvent.from(m.readTree("{\"type\":\"reminder\",\"event\":\"missed\"}"));
        assertThat(e.status()).isEqualTo("missed");
        assertThat(e.displayLine()).isEqualTo("reminder missed");
        assertThat(LiveEvent.from(null).type()).isEqualTo("event");
        assertThat(LiveEvent.from(m.nullNode()).subjectId()).isZero();
    }
}
