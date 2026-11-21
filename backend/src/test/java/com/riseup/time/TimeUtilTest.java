package com.riseup.time;

import com.riseup.error.ValidationFailedException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Time-zone, repeat-pattern and quiet-hour rules used by alarms (F01) and reminders (F08). */
class TimeUtilTest {
    private static final String TO = "America/Toronto";

    @ParameterizedTest
    @ValueSource(strings = {"00:00", "07:05", "23:59"})
    void validTimes(String t) {
        assertThat(TimeUtil.isValidHhmm(t)).isTrue();
        assertThat(TimeUtil.parseHhmm(t)).isInstanceOf(LocalTime.class);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"24:00", "12:60", "7", "7:05", "07:5", "ab:cd", "07:00pm"})
    void invalidTimesNameTheField(String t) {
        assertThat(TimeUtil.isValidHhmm(t)).isFalse();
        assertThatThrownBy(() -> TimeUtil.parseHhmm(t)).isInstanceOf(ValidationFailedException.class)
                .hasMessageContaining("HH:MM");
    }

    @Test void unknownOrBlankZoneFallsBackToUtc() {
        assertThat(TimeUtil.getZone("Mars/Olympus")).isEqualTo(ZoneOffset.UTC);
        assertThat(TimeUtil.getZone(null).getId()).isEqualTo("UTC");
        assertThat(TimeUtil.getZone(TO).getId()).isEqualTo(TO);
    }

    @Test void utcLocalRoundTripAcrossDst() {
        LocalDateTime summer = LocalDateTime.of(2026, 7, 1, 12, 0);   // EDT = UTC-4
        LocalDateTime winter = LocalDateTime.of(2026, 12, 1, 12, 0);  // EST = UTC-5
        assertThat(TimeUtil.toLocal(summer, TO)).isEqualTo(LocalDateTime.of(2026, 7, 1, 8, 0));
        assertThat(TimeUtil.toLocal(winter, TO)).isEqualTo(LocalDateTime.of(2026, 12, 1, 7, 0));
        assertThat(TimeUtil.toUtcNaive(TimeUtil.toLocal(winter, TO), TO)).isEqualTo(winter);
        assertThat(TimeUtil.toLocal(null, TO)).isNull();
        assertThat(TimeUtil.toUtcNaive(null, TO)).isNull();
    }

    @Test void repeatPatterns() {
        assertThat(TimeUtil.repeatDays("once")).isNull();
        assertThat(TimeUtil.repeatDays(null)).isNull();
        assertThat(TimeUtil.repeatDays("DAILY")).hasSize(7);
        assertThat(TimeUtil.repeatDays("weekdays")).containsExactlyInAnyOrder(0, 1, 2, 3, 4);
        assertThat(TimeUtil.repeatDays("weekends")).containsExactlyInAnyOrder(5, 6);
        assertThat(TimeUtil.repeatDays("custom:mon, wed,fri")).containsExactlyInAnyOrder(0, 2, 4);
    }

    @ParameterizedTest
    @ValueSource(strings = {"custom:", "custom:funday", "hourly", "every day"})
    void badRepeatPatterns(String p) {
        assertThatThrownBy(() -> TimeUtil.validateRepeat(p)).isInstanceOf(ValidationFailedException.class);
    }

    @ParameterizedTest(name = "{0} {1} at now={2} -> {3}")
    @CsvSource({
            // Monday 2026-10-19 10:00 UTC = 06:00 Toronto
            "07:00,once,2026-10-19T10:00,2026-10-19T11:00",       // later today
            "05:00,once,2026-10-19T10:00,2026-10-20T09:00",       // already passed -> tomorrow
            "06:00,once,2026-10-19T10:00,2026-10-20T10:00",       // exactly now is not 'after' -> tomorrow
            "07:00,weekends,2026-10-19T10:00,2026-10-24T11:00",   // next Saturday
            "07:00,custom:fri,2026-10-19T10:00,2026-10-23T11:00",
            "07:00,daily,2026-10-31T12:00,2026-11-01T12:00"       // DST ends Nov 1: 07:00 EST = 12:00 UTC
    })
    void nextAlarmOccurrence(String time, String pattern, String now, String expected) {
        assertThat(TimeUtil.nextAlarmOccurrence(time, pattern, TO, LocalDateTime.parse(now)))
                .isEqualTo(LocalDateTime.parse(expected));
    }

    @ParameterizedTest(name = "{1} after {0} -> {2}")
    @CsvSource({
            "2026-10-19T13:00,daily,2026-10-20T13:00",
            "2026-10-19T13:00,weekly,2026-10-26T13:00",
            "2026-10-23T13:00,weekdays,2026-10-26T13:00",          // Friday -> Monday
            "2026-10-31T13:00,daily,2026-11-01T14:00"              // keeps 09:00 local across DST
    })
    void nextReminderOccurrence(String prev, String pattern, String expected) {
        assertThat(TimeUtil.nextReminderOccurrence(LocalDateTime.parse(prev), pattern, null, TO))
                .isEqualTo(LocalDateTime.parse(expected));
    }

    @Test void reminderSeriesTimeOverridesAndNoneStops() {
        assertThat(TimeUtil.nextReminderOccurrence(LocalDateTime.parse("2026-10-19T13:00"), "daily", "18:30", TO))
                .isEqualTo(LocalDateTime.parse("2026-10-20T22:30"));
        assertThat(TimeUtil.nextReminderOccurrence(LocalDateTime.parse("2026-10-19T13:00"), "none", null, TO)).isNull();
        assertThat(TimeUtil.nextReminderOccurrence(LocalDateTime.parse("2026-10-19T13:00"), null, null, TO)).isNull();
        assertThatThrownBy(() -> TimeUtil.nextReminderOccurrence(LocalDateTime.parse("2026-10-19T13:00"), "monthly", null, TO))
                .isInstanceOf(ValidationFailedException.class);
    }

    @ParameterizedTest(name = "local {0} in {1}-{2}: {3}")
    @CsvSource({
            "23:30,22:00,07:00,true", "06:59,22:00,07:00,true", "07:00,22:00,07:00,false", "12:00,22:00,07:00,false",
            "13:00,12:00,14:00,true", "14:00,12:00,14:00,false", "11:59,12:00,14:00,false"
    })
    void quietHoursIncludingOvernightWindows(String local, String start, String end, boolean quiet) {
        LocalDateTime utc = TimeUtil.toUtcNaive(LocalDateTime.of(2026, 10, 19, 0, 0).with(LocalTime.parse(local)), TO);
        assertThat(TimeUtil.inQuietHours(utc, TO, start, end)).isEqualTo(quiet);
    }

    @Test void quietHoursOffWhenUnset() {
        assertThat(TimeUtil.inQuietHours(LocalDateTime.now(), TO, null, "07:00")).isFalse();
        assertThat(TimeUtil.inQuietHours(LocalDateTime.now(), TO, "22:00", "bad")).isFalse();
    }

    @ParameterizedTest
    @CsvSource({"7d,7", "30,30", " 90D ,90", "1d,1", "365d,365"})
    void ranges(String raw, int days) {
        assertThat(TimeUtil.parseRange(raw)).isEqualTo(days);
    }

    @ParameterizedTest
    @NullAndEmptySource
    @ValueSource(strings = {"0d", "366d", "2w", "-7d", "abc"})
    void badRanges(String raw) {
        assertThatThrownBy(() -> TimeUtil.parseRange(raw)).isInstanceOf(ValidationFailedException.class)
                .hasMessageContaining("Range");
    }

    @Test void formatting() {
        assertThat(TimeUtil.isoZ(LocalDateTime.parse("2026-10-19T10:00"))).isEqualTo("2026-10-19T10:00Z");
        assertThat(TimeUtil.isoZ(null)).isNull();
        assertThat(TimeUtil.localFmt(LocalDateTime.parse("2026-10-19T10:05"), TO)).isEqualTo("2026-10-19 06:05");
        assertThat(TimeUtil.localFmt(null, TO)).isNull();
    }
}
