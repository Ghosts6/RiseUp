package com.riseup.ai;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;

import java.time.LocalDateTime;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/** Rule-based reminder parser (the AI fallback): generated sentences with known meaning. */
class MockNlpProperties {
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 7, 14, 20);

    @Provide Arbitrary<String> tasks() {
        return Arbitraries.of("call mom", "pay rent", "stretch", "submit the lab report", "water plants", "take medicine");
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> draft(String text) {
        Map<String, Object> out = MockNlp.parseReminderText(text, NOW.toString());
        assertThat(out.get("status")).as(text).isIn("ok", "past_time");
        return (Map<String, Object>) out.get("draft");
    }

    @Property
    void relativeMinutesAndHours(@ForAll("tasks") String task, @ForAll @IntRange(min = 1, max = 600) int n, @ForAll boolean hours) {
        String text = "remind me to " + task + " in " + n + (hours ? " hours" : " minutes");
        LocalDateTime expected = hours ? NOW.plusHours(n) : NOW.plusMinutes(n);
        Map<String, Object> d = draft(text);
        assertThat(d.get("due")).isEqualTo(expected.toString().length() == 16 ? expected + ":00" : expected.toString());
        assertThat(d.get("title").toString().toLowerCase()).isEqualTo(task);
    }

    @Property
    void tomorrowAtTwelveHourClock(@ForAll("tasks") String task, @ForAll @IntRange(min = 1, max = 12) int h,
                                   @ForAll("meridiem") String ampm) {
        int hour24 = h % 12 + (ampm.strip().startsWith("p") ? 12 : 0);
        Map<String, Object> d = draft(task + " tomorrow at " + h + ampm);
        assertThat(d.get("due")).isEqualTo(String.format("2026-11-08T%02d:00:00", hour24));
        assertThat(d.get("title").toString().toLowerCase()).isEqualTo(task);
    }

    @Provide Arbitrary<String> meridiem() { return Arbitraries.of("am", "pm", " am", " pm", "a.m.", " p.m."); }

    @Property
    void anySentenceGetsAValidEnvelope(@ForAll String text) {
        Map<String, Object> out = MockNlp.parseReminderText(text, NOW.toString());
        assertThat(out.get("status")).isIn("ok", "past_time", "needs_clarification");
        if (!"needs_clarification".equals(out.get("status"))) {
            @SuppressWarnings("unchecked")
            Map<String, Object> d = (Map<String, Object>) out.get("draft");
            assertThat(d.get("title").toString()).isNotBlank();
        }
    }
}
