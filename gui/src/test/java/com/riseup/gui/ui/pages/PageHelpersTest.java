package com.riseup.gui.ui.pages;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Pure logic inside the JavaFX pages: what the GUI sends to the API (challenge configs, channel names, minutes)
 * and how API values are shown to the user. View layout itself is covered by the demo/manual checks.
 */
class PageHelpersTest {
    private final ObjectMapper m = new ObjectMapper();

    // ---------------------------------------------------------------- AlarmFormPage → API

    @Test void challengeConfigIsWhatTheBackendParses() {
        assertThat(AlarmFormPage.buildChallengeConfig("Math", "Hard", "3 questions", null))
                .isEqualTo("{\"difficulty\":\"hard\",\"questions\":3}");
        assertThat(AlarmFormPage.buildChallengeConfig("Custom", null, null, "  Make your bed "))
                .isEqualTo("{\"difficulty\":\"medium\",\"questions\":1,\"text\":\"Make your bed\"}");
        assertThat(AlarmFormPage.buildChallengeConfig("Trivia", "Easy", "x", "ignored"))
                .isEqualTo("{\"difficulty\":\"easy\",\"questions\":1}");
    }

    @ParameterizedTest
    @CsvSource({"Math,math", "Trivia,trivia", "Photo object,object_detection", "Custom,custom", "Anything,math"})
    void challengeLabelsMapBothWays(String label, String key) {
        assertThat(AlarmFormPage.challengeKey(label)).isEqualTo(key);
        if (!"Anything".equals(label)) assertThat(AlarmFormPage.prettyChallenge(key)).isEqualTo(label);
        assertThat(SettingsPage.challengeToApi(label)).isEqualTo(key);
        if (!"Anything".equals(label)) assertThat(SettingsPage.challengeFromApi(key)).isEqualTo(label);
    }

    @Test void difficultyAndQuestionParsing() {
        assertThat(AlarmFormPage.diffKey(null)).isEqualTo("medium");
        assertThat(AlarmFormPage.prettyDiff("HARD")).isEqualTo("Hard");
        assertThat(AlarmFormPage.prettyDiff(null)).isEqualTo("Medium");
        assertThat(AlarmFormPage.prettyDiff("easy")).isEqualTo("Easy");
        assertThat(AlarmFormPage.parseQuestions("5 questions")).isEqualTo(5);
        assertThat(AlarmFormPage.parseQuestions(null)).isEqualTo(1);
        assertThat(AlarmFormPage.parseQuestions("none")).isEqualTo(1);
    }

    // ---------------------------------------------------------------- SettingsPage

    @Test void settingsHelpers() throws Exception {
        assertThat(SettingsPage.parseMinutes("15 minutes", 10)).isEqualTo(15);
        assertThat(SettingsPage.parseMinutes(null, 10)).isEqualTo(10);
        assertThat(SettingsPage.parseMinutes("soon", 10)).isEqualTo(10);
        assertThat(SettingsPage.blankToNull("  ")).isNull();
        assertThat(SettingsPage.blankToNull(" 22:00 ")).isEqualTo("22:00");
        assertThat(SettingsPage.prettyChannel("sms")).isEqualTo("Sms");
        assertThat(SettingsPage.prettyChannel(null)).isEmpty();
        assertThat(SettingsPage.prettyConsent("granted")).isEqualTo("Consented");
        assertThat(SettingsPage.prettyConsent("no")).isEqualTo("Declined");
        assertThat(SettingsPage.prettyConsent(null)).isEqualTo("Pending consent");
        assertThat(SettingsPage.challengeFromApi("photo")).isEqualTo("Photo object");
        assertThat(SettingsPage.challengeFromApi(null)).isEqualTo("Math");
        assertThat(SettingsPage.challengeToApi(null)).isEqualTo("math");
        assertThat(SettingsPage.summarizeMap(m.readTree("{\"twilio\":\"mock\",\"llm\":\"ok\",\"email\":\"off\"}")))
                .isEqualTo("Twilio: demo mode · Llm: ready · Email: off");
        assertThat(SettingsPage.summarizeMap(null)).isEqualTo("Not configured yet");
        assertThat(SettingsPage.summarizeMap(m.readTree("{}"))).isEqualTo("All quiet");
        assertThat(SettingsPage.summarizeMap(m.readTree("\"live\""))).isEqualTo("live");
    }

    // ---------------------------------------------------------------- DashboardPage / TasksPage

    @ParameterizedTest
    @CsvSource({"07:05,7:05 AM", "00:00,12:00 AM", "12:30,12:30 PM", "23:59,11:59 PM", "bad,bad"})
    void twelveHourClock(String hhmm, String shown) {
        assertThat(DashboardPage.friendlyTime(hhmm)).isEqualTo(shown);
    }

    @Test void dashboardLabels() {
        assertThat(DashboardPage.isRinging("ringing")).isTrue();
        assertThat(DashboardPage.isRinging("escalating")).isTrue();
        assertThat(DashboardPage.isRinging("snoozed")).isTrue();
        assertThat(DashboardPage.isRinging("scheduled")).isFalse();
        assertThat(DashboardPage.isRinging(null)).isFalse();
        assertThat(DashboardPage.isClosed("Completed")).isTrue();
        assertThat(DashboardPage.isClosed("notifying")).isFalse();
        assertThat(DashboardPage.prettyRepeat("once")).isEqualTo("Once");
        assertThat(DashboardPage.prettyRepeat(null)).isEqualTo("Once");
        assertThat(DashboardPage.prettyRepeat("custom:mon,wed")).isEqualTo("Custom");
        assertThat(DashboardPage.prettyRepeat("weekdays")).isEqualTo("Weekdays");
        assertThat(DashboardPage.prettyChallenge("object_detection")).isEqualTo("Photo object");
        assertThat(DashboardPage.prettyChallenge("series")).isEqualTo("series");
        assertThat(DashboardPage.prettyChallenge(null)).isEqualTo("Math");
        assertThat(TasksPage.normalizeKind("Event")).isEqualTo("event");
        assertThat(TasksPage.normalizeKind(null)).isEqualTo("task");
        assertThat(TasksPage.prettyKind("event")).isEqualTo("Event");
        assertThat(TasksPage.prettyKind("task")).isEqualTo("Task");
        assertThat(TasksPage.extractSound("{\"sound\":\"radar\"}")).isEqualTo("radar");
        assertThat(TasksPage.extractSound("plain note")).isEmpty();
        assertThat(TasksPage.extractSound("{broken")).isEmpty();
        assertThat(TasksPage.extractSound(null)).isEmpty();
    }

    // ---------------------------------------------------------------- AlarmRingingPage photo gate (F02)

    @Test void photoGateMatchesCliAndBackendRules() {
        byte[] jpeg = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x00, 0x01};
        byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 0x00};
        assertThat(AlarmRingingPage.photoProblem(jpeg)).isNull();
        assertThat(AlarmRingingPage.photoProblem(png)).isNull();
        assertThat(AlarmRingingPage.photoProblem("GIF89a....".getBytes())).isEqualTo("Only JPEG or PNG photos are supported.");
        assertThat(AlarmRingingPage.photoProblem(new byte[0])).isEqualTo("Only JPEG or PNG photos are supported.");
        byte[] big = new byte[AlarmRingingPage.MAX_PHOTO_BYTES + 1];
        big[0] = (byte) 0xFF; big[1] = (byte) 0xD8; big[2] = (byte) 0xFF;
        assertThat(AlarmRingingPage.photoProblem(big)).isEqualTo("Photo is larger than 5 MB. Choose a smaller one.");
    }

    // ---------------------------------------------------------------- History / Insights / Agent formatting

    @Test void historyAndInsightsFormatting() throws Exception {
        assertThat(HistoryPage.prettyKind("escalation")).isEqualTo("Escalation");
        assertThat(HistoryPage.prettyKind("alarm_log")).isEqualTo("Alarm");
        assertThat(HistoryPage.prettyKind("event")).isEqualTo("Reminder");
        assertThat(HistoryPage.prettyKind("checkin")).isEqualTo("Checkin");
        assertThat(HistoryPage.prettyKind(" ")).isEqualTo("Item");
        assertThat(HistoryPage.humanizeKey("decided_by")).isEqualTo("Decided by");
        assertThat(HistoryPage.humanizeKey("_")).isEqualTo("_");
        assertThat(HistoryPage.friendlyNode(m.readTree("[\"sms\",\"\",\"call\"]"))).isEqualTo("sms, call");
        assertThat(HistoryPage.friendlyNode(m.readTree("{\"a\":1}"))).isEqualTo("{\"a\":1}");
        assertThat(HistoryPage.friendlyNode(null)).isEmpty();
        assertThat(HistoryPage.friendlyNode(m.readTree("\"2030-01-02T07:00\""))).isEqualTo("Wed Jan 2 · 07:00");

        assertThat(InsightsPage.friendlyValue(m.readTree("0.75"))).isEqualTo("75%");
        assertThat(InsightsPage.friendlyValue(m.readTree("3"))).isEqualTo("3");
        assertThat(InsightsPage.friendlyValue(m.readTree("true"))).isEqualTo("Yes");
        assertThat(InsightsPage.friendlyValue(m.readTree("[]"))).isEqualTo("None yet");
        assertThat(InsightsPage.friendlyValue(m.readTree("{\"sms\":{\"success_rate\":0.5}}"))).isEqualTo("Sms: Success rate: 50%");
        assertThat(InsightsPage.friendlyValue(m.readTree("{}"))).isEqualTo("None");
        assertThat(InsightsPage.friendlyValue(m.readTree("\" \""))).isEqualTo("None");
        assertThat(InsightsPage.friendlyValue(null)).isEqualTo("None");
        assertThat(InsightsPage.humanizeKey("wake_hour")).isEqualTo("Wake hour");
    }

    @Test void agentRelativeTimes() {
        Instant now = Instant.now();
        assertThat(AgentPage.relativeTime(null)).isEmpty();
        assertThat(AgentPage.relativeTime(now)).isEqualTo("Just now");
        assertThat(AgentPage.relativeTime(now.minus(5, ChronoUnit.MINUTES))).isEqualTo("5m ago");
        assertThat(AgentPage.relativeTime(now.minus(3, ChronoUnit.HOURS))).isEqualTo("3h ago");
        assertThat(AgentPage.relativeTime(now.minus(2, ChronoUnit.DAYS))).isNotBlank();
        assertThat(AgentPage.relativeTime(now.minus(30, ChronoUnit.DAYS))).isNotBlank();
    }
}
