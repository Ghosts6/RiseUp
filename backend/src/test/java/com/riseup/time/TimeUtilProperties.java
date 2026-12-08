package com.riseup.time;

import com.riseup.error.ValidationFailedException;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Assume;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;

import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Rule-based random testing (EECS3311 lecture 14): inputs are generated inside the valid domain plus its
 * boundaries, and each property is an invariant that must hold for every generated value.
 */
class TimeUtilProperties {
    private static final String[] ZONES = {"UTC", "America/Toronto", "America/Vancouver", "Europe/London",
            "Asia/Tokyo", "Australia/Sydney", "Asia/Kolkata"};

    @Provide Arbitrary<String> zones() { return Arbitraries.of(ZONES); }

    /** Instants across 2026–2027, including both DST transitions. */
    @Provide Arbitrary<LocalDateTime> instants() {
        return Arbitraries.longs().between(0, 2L * 365 * 24 * 60)
                .map(m -> LocalDateTime.of(2026, 1, 1, 0, 0).plusMinutes(m));
    }

    @Provide Arbitrary<String> patterns() {
        return Arbitraries.of("once", "daily", "weekdays", "weekends", "custom:mon,wed,fri", "custom:sun", "custom:tue,sat");
    }

    @Property
    void everyRealClockTimeIsAcceptedAndParsedBack(@ForAll @IntRange(min = 0, max = 23) int h,
                                                  @ForAll @IntRange(min = 0, max = 59) int m) {
        String hhmm = String.format("%02d:%02d", h, m);
        assertThat(TimeUtil.isValidHhmm(hhmm)).isTrue();
        assertThat(TimeUtil.parseHhmm(hhmm)).isEqualTo(LocalTime.of(h, m));
    }

    @Property
    void outOfRangeClockTimesAreRejected(@ForAll @IntRange(min = 0, max = 99) int h,
                                         @ForAll @IntRange(min = 0, max = 99) int m) {
        Assume.that(h > 23 || m > 59);
        String hhmm = String.format("%02d:%02d", h, m);
        assertThat(TimeUtil.isValidHhmm(hhmm)).isFalse();
        assertThatThrownBy(() -> TimeUtil.parseHhmm(hhmm)).isInstanceOf(ValidationFailedException.class);
    }

    @Property
    void localUtcRoundTripIsLosslessOutsideDstGaps(@ForAll("instants") LocalDateTime local, @ForAll("zones") String tz) {
        Assume.that(ZoneId.of(tz).getRules().getValidOffsets(local).size() == 1);   // skip gap/overlap minutes
        assertThat(TimeUtil.toLocal(TimeUtil.toUtcNaive(local, tz), tz)).isEqualTo(local);
    }

    @Property(tries = 500)
    void nextAlarmIsTheFirstMatchingFutureOccurrence(@ForAll @IntRange(min = 0, max = 23) int h,
                                                    @ForAll @IntRange(min = 0, max = 59) int m,
                                                    @ForAll("patterns") String pattern,
                                                    @ForAll("zones") String tz,
                                                    @ForAll("instants") LocalDateTime nowUtc) {
        String hhmm = String.format("%02d:%02d", h, m);
        LocalDateTime next = TimeUtil.nextAlarmOccurrence(hhmm, pattern, tz, nowUtc);
        assertThat(next).isAfter(nowUtc);
        assertThat(ChronoUnit.HOURS.between(nowUtc, next)).isLessThanOrEqualTo(8 * 24);
        LocalDateTime local = TimeUtil.toLocal(next, tz);
        var days = TimeUtil.repeatDays(pattern);
        if (days != null) assertThat(days).contains(local.getDayOfWeek().getValue() - 1);
        boolean inGap = ZoneId.of(tz).getRules().getValidOffsets(local.toLocalDate().atTime(h, m)).isEmpty();
        if (!inGap) assertThat(local.toLocalTime()).isEqualTo(LocalTime.of(h, m));
    }

    @Property(tries = 500)
    void quietWindowAndItsComplementCoverEachMinuteExactlyOnce(@ForAll @IntRange(min = 0, max = 1439) int start,
                                                               @ForAll @IntRange(min = 0, max = 1439) int end,
                                                               @ForAll("instants") LocalDateTime nowUtc,
                                                               @ForAll("zones") String tz) {
        Assume.that(start != end);
        String s = String.format("%02d:%02d", start / 60, start % 60);
        String e = String.format("%02d:%02d", end / 60, end % 60);
        boolean quiet = TimeUtil.inQuietHours(nowUtc, tz, s, e);
        boolean other = TimeUtil.inQuietHours(nowUtc, tz, e, s);
        assertThat(quiet ^ other).as("%s-%s vs %s-%s", s, e, e, s).isTrue();
    }

    @Property
    void rangesInsideOneYearParse(@ForAll @IntRange(min = 1, max = 365) int days, @ForAll boolean suffix) {
        assertThat(TimeUtil.parseRange(days + (suffix ? "d" : ""))).isEqualTo(days);
    }

    @Property
    void rangesOutsideOneYearAreRejected(@ForAll @IntRange(min = 366, max = 100_000) int days) {
        assertThatThrownBy(() -> TimeUtil.parseRange(days + "d")).isInstanceOf(ValidationFailedException.class);
        assertThatThrownBy(() -> TimeUtil.parseRange("0d")).isInstanceOf(ValidationFailedException.class);
    }

    @Property
    void arbitraryRangeTextOnlyFailsWithValidationError(@ForAll String raw) {
        try {
            assertThat(TimeUtil.parseRange(raw)).isBetween(1, 365);
        } catch (ValidationFailedException expected) {
            // the only acceptable failure (weak oracle: no other exception type)
        }
    }

    @Provide Arbitrary<String> repeats() {
        return Combinators.combine(Arbitraries.of("daily", "weekly", "weekdays"), Arbitraries.of(ZONES)).as((p, z) -> p + "|" + z);
    }

    @Property
    void nextReminderOccurrenceKeepsLocalWallTime(@ForAll("repeats") String spec, @ForAll("instants") LocalDateTime prevUtc) {
        String pattern = spec.split("\\|")[0], tz = spec.split("\\|")[1];
        LocalDateTime next = TimeUtil.nextReminderOccurrence(prevUtc, pattern, null, tz);
        LocalDateTime prevLocal = TimeUtil.toLocal(prevUtc, tz), nextLocal = TimeUtil.toLocal(next, tz);
        assertThat(next).isAfter(prevUtc);
        Assume.that(ZoneId.of(tz).getRules().getValidOffsets(nextLocal.toLocalDate().atTime(prevLocal.toLocalTime())).size() == 1);
        assertThat(nextLocal.toLocalTime()).isEqualTo(prevLocal.toLocalTime());
        if ("weekdays".equals(pattern)) assertThat(nextLocal.getDayOfWeek().getValue()).isLessThanOrEqualTo(5);
        if ("weekly".equals(pattern)) assertThat(nextLocal.toLocalDate()).isEqualTo(prevLocal.toLocalDate().plusDays(7));
    }
}
