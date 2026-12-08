package com.riseup.cli.commands;

import com.riseup.cli.command.UserInputError;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;

import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Rule-based random tests for the friendly --due syntax (task add / task edit). */
class DueParserProperties {
    private static final DateTimeFormatter OUT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    @Provide Arbitrary<LocalDateTime> nows() {
        return Arbitraries.longs().between(0, 3L * 365 * 24 * 60).map(m -> LocalDateTime.of(2026, 1, 1, 0, 0).plusMinutes(m));
    }

    @Provide Arbitrary<String> minuteUnits() { return Arbitraries.of("m", "min", "mins", "minute", "minutes"); }

    @Provide Arbitrary<String> hourUnits() { return Arbitraries.of("h", "hr", "hrs", "hour", "hours"); }

    @Property
    void inNMinutes(@ForAll("nows") LocalDateTime now, @ForAll @IntRange(min = 0, max = 10_000) int n,
                    @ForAll("minuteUnits") String unit, @ForAll boolean space) {
        assertThat(DueParser.normalize("in " + n + (space ? " " : "") + unit, now)).isEqualTo(now.plusMinutes(n).format(OUT));
    }

    @Property
    void inNHours(@ForAll("nows") LocalDateTime now, @ForAll @IntRange(min = 0, max = 1000) int n, @ForAll("hourUnits") String unit) {
        assertThat(DueParser.normalize("In " + n + " " + unit, now)).isEqualTo(now.plusHours(n).format(OUT));
    }

    @Property
    void dayWith24HourClock(@ForAll("nows") LocalDateTime now, @ForAll boolean tomorrow, @ForAll boolean at,
                            @ForAll @IntRange(min = 0, max = 23) int h, @ForAll @IntRange(min = 0, max = 59) int m) {
        String text = (tomorrow ? "tomorrow" : "today") + (at ? " at " : " ") + h + ":" + String.format("%02d", m);
        LocalDateTime expected = now.toLocalDate().plusDays(tomorrow ? 1 : 0).atTime(h, m);
        assertThat(DueParser.normalize(text, now)).isEqualTo(expected.format(OUT));
    }

    @Property
    void dayWith12HourClock(@ForAll("nows") LocalDateTime now, @ForAll @IntRange(min = 1, max = 12) int h, @ForAll boolean pm) {
        int hour = h % 12 + (pm ? 12 : 0);
        assertThat(DueParser.normalize("tomorrow " + h + (pm ? "pm" : "am"), now))
                .isEqualTo(now.toLocalDate().plusDays(1).atTime(hour, 0).format(OUT));
    }

    @Property
    void impossibleClockTimesAreRejected(@ForAll("nows") LocalDateTime now, @ForAll @IntRange(min = 24, max = 99) int h) {
        assertThatThrownBy(() -> DueParser.normalize("today " + h + ":00", now)).isInstanceOf(UserInputError.class);
        assertThatThrownBy(() -> DueParser.normalize("today " + (h % 12 == 0 ? 13 : h) + "pm", now)).isInstanceOf(UserInputError.class);
    }

    /** Weak oracle: arbitrary user text either parses or gives the friendly usage error, never a stack trace. */
    @Property(tries = 2000)
    void anyTextOnlyFailsWithUsageError(@ForAll("dueish") String raw) {
        try {
            DueParser.normalize(raw, LocalDateTime.of(2026, 11, 7, 14, 20));
        } catch (UserInputError expected) {
            // friendly message, exit code 2
        }
    }

    @Provide Arbitrary<String> dueish() {
        return Arbitraries.oneOf(
                Arbitraries.strings().ofMaxLength(30),
                Arbitraries.strings().numeric().ofMinLength(1).ofMaxLength(25).map(d -> "in " + d + " minutes"),
                Arbitraries.strings().numeric().ofMinLength(1).ofMaxLength(25).map(d -> "in " + d + " hours"),
                Arbitraries.strings().numeric().ofMinLength(1).ofMaxLength(12).map(d -> "today " + d),
                Arbitraries.strings().numeric().ofMinLength(1).ofMaxLength(12).map(d -> "tomorrow " + d + ":" + d + "pm"));
    }
}
