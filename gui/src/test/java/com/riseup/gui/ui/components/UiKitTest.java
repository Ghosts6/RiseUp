package com.riseup.gui.ui.components;

import com.riseup.gui.api.ApiException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeParseException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Date/time helpers behind the task and alarm forms, and the error text shown in toasts. */
class UiKitTest {
    @ParameterizedTest
    @ValueSource(strings = {"2026-11-08T09:30", "2026-11-08T09:30:00", "2026-11-08T09:30:00Z", "2026-11-08T09:30:00.123456",
            "2026-11-08 09:30"})
    void parsesEveryDueFormatTheApiReturns(String raw) {
        assertThat(UiKit.parseFlexibleDateTime(raw)).isEqualTo(LocalDateTime.of(2026, 11, 8, 9, 30));
    }

    @Test void rejectsGarbage() {
        assertThatThrownBy(() -> UiKit.parseFlexibleDateTime("tomorrow")).isInstanceOf(DateTimeParseException.class);
    }

    @Test void friendlyDueTodayTomorrowAndOtherDays() {
        LocalDate today = LocalDate.now();
        assertThat(UiKit.friendlyDue(today + "T08:05")).isEqualTo("Today 08:05");
        assertThat(UiKit.friendlyDue(today.plusDays(1) + "T21:00:00Z")).isEqualTo("Tomorrow 21:00");
        assertThat(UiKit.friendlyDue("2030-01-02T07:00")).isEqualTo("Wed Jan 2 · 07:00");
        assertThat(UiKit.friendlyDue(null)).isEqualTo("No due time");
        assertThat(UiKit.friendlyDue("soonish")).isEqualTo("soonish");
    }

    @Test void dueBuilders() {
        assertThat(UiKit.dueAt(LocalDate.of(2026, 11, 8), LocalTime.of(9, 0))).isEqualTo("2026-11-08T09:00");
        assertThat(UiKit.dueInMinutes(30)).hasSize(16);
        assertThat(UiKit.parseFlexibleDateTime(UiKit.tonight()).getHour()).isEqualTo(20);
        assertThat(UiKit.parseFlexibleDateTime(UiKit.tomorrowMorning()))
                .isEqualTo(LocalDateTime.of(LocalDate.now().plusDays(1), LocalTime.of(9, 0)));
        assertThat(DateTimePickers.toDueIso(LocalDate.of(2026, 1, 5), LocalTime.of(6, 45))).isEqualTo("2026-01-05T06:45");
        assertThat(DateTimePickers.formatDay(null)).isEqualTo("Pick a day");
        assertThat(DateTimePickers.formatTime(null)).isEqualTo("Pick a time");
        assertThat(DateTimePickers.formatDay(LocalDate.of(2026, 11, 8))).isEqualTo("Sun, Nov 8 2026");
    }

    @Test void timeValidationMatchesBackend() {
        assertThat(UiKit.isValidTime("07:30")).isTrue();
        assertThat(UiKit.isValidTime(" 23:59 ")).isTrue();
        assertThat(UiKit.isValidTime("7:30")).isFalse();
        assertThat(UiKit.isValidTime("24:00")).isFalse();
    }

    @Test void userErrorNeverShowsRawJson() {
        assertThat(UiKit.userError(new ApiException("Alarm is not ringing"))).isEqualTo("That alarm isn’t ringing right now.");
        assertThat(UiKit.userError(new RuntimeException("HTTP 422: {\"detail\":\"Snooze limit reached\"}")))
                .isEqualTo("You’ve used all your snoozes. Finish the challenge to dismiss it.");
        assertThat(UiKit.userError(new RuntimeException("HTTP 500: {broken"))).isEqualTo("That action isn’t allowed right now.");
        assertThat(UiKit.userError(new RuntimeException())).isEqualTo("Something went wrong.");
        assertThat(UiKit.userError(new RuntimeException("plain"))).isEqualTo("plain");
        StringBuilder got = new StringBuilder();
        UiKit.withFeedback(got::append, () -> { throw new IllegalStateException("nope"); });
        assertThat(got).hasToString("nope");
    }
}
