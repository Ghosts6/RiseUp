package com.riseup.gui.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.TextInputControl;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Headless JavaFX tests (TestFX + Monocle) of the real pages: user actions in the GUI produce the right REST calls,
 * and API data / errors are shown to the user.
 */
class PagesGuiTest {

    @Nested class Dashboard extends GuiTestSupport {
        @Test void showsAlarmsTasksBriefingAndNotifications() {
            go("Dashboard");
            assertThat(shows("Work")).isTrue();
            assertThat(shows("7:30 AM")).isTrue();
            assertThat(shows("Buy milk")).isTrue();
            assertThat(shows("1 alarm and 1 task today.")).isTrue();
            assertThat(shows("Alarm ringing")).isTrue();
        }

        @Test void taskQuickActionsCallTheApi() {
            go("Dashboard");
            click("Snooze 10m");
            assertThat(lastBody("POST", "/api/reminders/11/snooze")).contains("\"minutes\":10");
            click("Done");
            assertThat(backend.sent("POST", "/api/reminders/11/complete")).hasSize(1);
            click("Mark all read");
            assertThat(backend.sent("POST", "/api/notifications/read")).hasSize(1);
        }

        @Test void editOpensTheAlarmForm() {
            go("Dashboard");
            click("Edit");
            assertThat(shows("Save Changes")).isTrue();
            assertThat(backend.sent("GET", "/api/alarms/3")).isNotEmpty();
        }
    }

    @Nested class Tasks extends GuiTestSupport {
        @Test void addTaskPostsTitleAndDue() {
            go("Tasks");
            type(inputWithPrompt("What do you need to do?"), "Pay rent");
            click("Add task");
            String body = lastBody("POST", "/api/reminders");
            assertThat(body).contains("\"title\":\"Pay rent\"").contains("\"due\"").contains("\"category\":\"task\"");
        }

        @Test void emptyTitleIsNotSent() {
            go("Tasks");
            int before = backend.sent("POST", "/api/reminders").size();
            click("Add task");
            assertThat(backend.sent("POST", "/api/reminders")).hasSize(before);
        }

        @Test void fillFromTextUsesTheParser() {
            backend.on("POST /api/reminders/parse", """
                {"status":"ok","decided_by":"llm:openai","draft":{"title":"Call Mom","due":"2026-11-09T10:00:00",
                 "priority":"medium","category":"personal","repeat_pattern":"none","notification_type":"push"}}""");
            go("Tasks");
            type(inputWithPrompt("Remind me to call Mom"), "Remind me to call Mom tomorrow at 10am");
            click("Fill from text");
            assertThat(lastBody("POST", "/api/reminders/parse")).contains("call Mom tomorrow at 10am");
            eventually(() -> inputs().stream().anyMatch(t -> "Call Mom".equals(t.getText())));
        }

        @Test void apiValidationErrorIsShownNotThrown() {
            backend.on("POST /api/reminders", 422, "{\"detail\":\"This time has passed. Set for tomorrow instead?\",\"suggestion\":\"2026-11-10T09:00\"}");
            go("Tasks");
            type(inputWithPrompt("What do you need to do?"), "Late thing");
            click("Add task");
            eventually(() -> shows("This time has passed"));
        }
    }

    @Nested class AlarmForm extends GuiTestSupport {
        @Test void newAlarmSendsChallengeConfig() throws Exception {
            go("New Alarm");
            type(inputWithPrompt("Alarm name"), "Gym");
            click("Save Alarm");
            var body = new ObjectMapper().readTree(lastBody("POST", "/api/alarms"));
            assertThat(body.path("label").asText()).isEqualTo("Gym");
            assertThat(body.path("time").asText()).matches("\\d\\d:\\d\\d");
            assertThat(body.path("verification_task_type").asText()).isEqualTo("math");
            assertThat(new ObjectMapper().readTree(body.path("custom_task_text").asText()).path("questions").asInt()).isPositive();
        }

        @Test void editLoadsExistingAlarmAndPatches() {
            fx(() -> shell.openAlarmEditor(3));
            assertThat(inputs().stream().anyMatch(t -> "Work".equals(t.getText()))).isTrue();
            click("Save Changes");
            assertThat(lastBody("PATCH", "/api/alarms/3")).contains("\"label\":\"Work\"").contains("weekdays");
        }

        @Test void cancelReturnsToDashboard() {
            go("New Alarm");
            click("Cancel");
            assertThat(shows("1 alarm and 1 task today.")).isTrue();
        }
    }

    @Nested class Ringing extends GuiTestSupport {
        @Test void correctAnswerVerifies() {
            backend.on("POST /api/alarms/3/verify", "{\"success\":true,\"message\":\"Correct!\",\"checkin_at\":null}");
            fx(() -> shell.openRinging(3));
            assertThat(shows("Solve: (2 + 3) + 1")).isTrue();
            type(inputWithPrompt("Type your answer here"), "6");
            click("Verify & dismiss");
            assertThat(lastBody("POST", "/api/alarms/3/verify")).contains("\"answer\":\"6\"");
        }

        @Test void wrongAnswerShowsMessageAndStays() {
            backend.on("POST /api/alarms/3/verify", "{\"success\":false,\"message\":\"Not quite — try again.\",\"alarm_id\":3,"
                    + "\"challenge\":{\"type\":\"math\",\"question\":\"Solve: (4 + 4) + 0\",\"input\":\"number\"}}");
            fx(() -> shell.openRinging(3));
            type(inputWithPrompt("Type your answer here"), "1");
            click("Verify & dismiss");
            eventually(() -> shows("Not quite"));
            assertThat(button("Verify & dismiss")).isNotNull();
        }

        @Test void photoChallengeHidesAnswerBoxAndLocksVerifyUntilPhoto() {
            backend.on("GET /api/alarms/3/challenge", "{\"alarm_id\":3,\"status\":\"ringing\",\"challenge\":"
                    + "{\"type\":\"object_detection\",\"question\":\"Take a photo of your coffee mug.\",\"input\":\"photo\",\"target\":\"coffee mug\"}}");
            fx(() -> shell.openRinging(3));
            assertThat(shows("coffee mug")).isTrue();
            assertThat(shows("JPEG or PNG only")).isTrue();
            assertThat(button("Upload photo")).isNotNull();
            assertThat(button("Upload a photo to verify").isDisabled()).isTrue();
            assertThat(inputs().stream().noneMatch(t -> "Type your answer here".equals(t.getPromptText()))).isTrue();
        }

        @Test void snoozeAndLeavingAreHandled() {
            fx(() -> shell.openRinging(3));
            click("Snooze");
            assertThat(backend.sent("POST", "/api/alarms/3/snooze")).hasSize(1);
        }
    }

    @Nested class Settings extends GuiTestSupport {
        @Test void loadsPrefsAndSavesTheSamePayloadTheBackendValidates() throws Exception {
            go("Settings");
            assertThat(inputs().stream().anyMatch(t -> "+14165550123".equals(t.getText()))).isTrue();
            assertThat(shows("Sam")).isTrue();
            click("Save settings");
            var body = new ObjectMapper().readTree(lastBody("PATCH", "/api/prefs"));
            assertThat(body.path("quiet_hours_start").asText()).isEqualTo("22:00");
            assertThat(body.path("checkin_delay_minutes").asInt()).isEqualTo(10);
            assertThat(body.path("default_task_type").asText()).isEqualTo("math");
            assertThat(body.path("enabled_channels").toString()).contains("sms");
        }

        @Test void blankNameIsRejectedLocally() {
            go("Settings");
            type(inputWithPrompt("Your name"), "  ");
            click("Save settings");
            assertThat(backend.sent("PATCH", "/api/prefs")).isEmpty();
            eventually(() -> shows("Name can’t be empty."));
        }

        @Test void testChannelAndAddContact() {
            backend.on("POST /api/prefs/test", "{\"success\":true,\"channel\":\"sms\",\"detail\":\"mock\"}");
            go("Settings");
            click("Test SMS");
            assertThat(lastBody("POST", "/api/prefs/test")).contains("\"channel\":\"sms\"");
            type(inputWithPrompt("Contact name"), "Alex");
            type(inputWithPrompt("Contact phone"), "+14165550111");
            click("Add");
            assertThat(lastBody("POST", "/api/contacts")).contains("\"name\":\"Alex\"").contains("+14165550111");
        }

        @Test void backendValidationMessageIsShown() {
            backend.on("PATCH /api/prefs", 422, "{\"detail\":\"Quiet hours must be HH:MM, e.g. 22:00\",\"field\":\"quiet_hours_start\"}");
            go("Settings");
            type(inputWithPrompt("e.g. 22:00"), "10pm");
            click("Save settings");
            eventually(() -> shows("Quiet hours must be HH:MM"));
        }
    }

    @Nested class Agent extends GuiTestSupport {
        @Test void proposedActionRunsOnlyAfterConfirm() {
            backend.on("POST /api/agent/chat", "{\"reply\":\"I can set that.\",\"provider\":\"llm:openai\",\"proposed_action\":"
                    + "{\"tool\":\"create_alarm\",\"args\":{\"time\":\"06:45\"},\"confirm_message\":\"Create this alarm?\"}}");
            backend.on("POST /api/agent/tools/execute", "{\"ok\":true,\"message\":\"Alarm set for 06:45.\"}");
            go("Agent");
            TextInputControl box = inputWithPrompt("Message RiseUp Agent");
            type(box, "wake me at 6:45");
            fx(() -> box.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED, "", "",
                    javafx.scene.input.KeyCode.ENTER, false, false, false, false)));
            eventually(() -> shows("I can set that."));
            assertThat(lastBody("POST", "/api/agent/chat")).contains("wake me at 6:45");
            assertThat(backend.sent("POST", "/api/agent/tools/execute")).isEmpty();
            click("Confirm");
            eventually(() -> !backend.sent("POST", "/api/agent/tools/execute").isEmpty());
            assertThat(lastBody("POST", "/api/agent/tools/execute")).contains("create_alarm").contains("06:45");
        }

        @Test void cancelDoesNotRunAction() {
            backend.on("POST /api/agent/chat", "{\"reply\":\"Want this?\",\"provider\":\"llm:openai\",\"proposed_action\":"
                    + "{\"tool\":\"create_reminder\",\"args\":{\"title\":\"x\"},\"confirm_message\":\"Create this reminder?\"}}");
            go("Agent");
            TextInputControl box = inputWithPrompt("Message RiseUp Agent");
            type(box, "remind me");
            fx(() -> box.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED, "", "",
                    javafx.scene.input.KeyCode.ENTER, false, false, false, false)));
            eventually(() -> shows("Want this?"));
            click("Cancel");
            assertThat(backend.sent("POST", "/api/agent/tools/execute")).isEmpty();
            click("New chat");
            click("History");
        }

        @Test void agentOutageIsReported() {
            backend.on("POST /api/agent/chat", 502, "{\"detail\":\"Agent unavailable: LLM chat unavailable\"}");
            go("Agent");
            TextInputControl box = inputWithPrompt("Message RiseUp Agent");
            type(box, "hello");
            fx(() -> box.fireEvent(new javafx.scene.input.KeyEvent(javafx.scene.input.KeyEvent.KEY_PRESSED, "", "",
                    javafx.scene.input.KeyCode.ENTER, false, false, false, false)));
            eventually(() -> shows("unavailable"));
        }
    }

    @Nested class InsightsRecommendationsHistory extends GuiTestSupport {
        @Test void insightsShowLearnedProfileAndChangeRange() {
            go("Insights");
            assertThat(backend.sent("GET", "/api/profile")).isNotEmpty();
            click("7 days");
            assertThat(backend.sent("GET", "/api/stats?range=7d")).isNotEmpty();
            // "Refresh my profile" asks for confirmation in a modal dialog, which is exercised manually in the demo
        }

        @Test void recommendationsGenerateAndAccept() {
            backend.on("POST /api/recommendations/generate", "{\"message\":\"1 idea\",\"items\":[{\"id\":1,\"title\":\"Enable SMS fallback\"}]}");
            go("Recommendations");
            assertThat(shows("Enable SMS fallback")).isTrue();
            click("Generate suggestions");
            assertThat(backend.sent("POST", "/api/recommendations/generate")).hasSize(1);
            click("Accept");
            assertThat(backend.sent("POST", "/api/recommendations/1/accept")).hasSize(1);
        }

        @Test void historyOpensDecisionExplanation() {
            go("History");
            click("Open");
            eventually(() -> shows("SMS worked before"));
            assertThat(shows("Escalation · sms")).isTrue();
            assertThat(backend.sent("GET", "/api/history/escalation/9")).isNotEmpty();
            click("Escalations");
            assertThat(backend.calls.stream().anyMatch(c -> c.path().contains("type=escalation"))).isTrue();
        }
    }

    @Nested class ShellAndLiveEvents extends GuiTestSupport {
        @Test void ringingEventOpensChallengeAndCheckInEventOpensCheckIn() throws Exception {
            ObjectMapper m = new ObjectMapper();
            fx(() -> shell.onLiveEvent(json(m, "{\"type\":\"status\",\"subject_type\":\"alarm\",\"subject_id\":3,\"status\":\"ringing\",\"title\":\"Work\"}")));
            eventually(() -> shows("Verify & dismiss"));
            fx(() -> shell.onLiveEvent(json(m, "{\"type\":\"status\",\"subject_type\":\"alarm\",\"subject_id\":3,\"status\":\"awaiting_checkin\"}")));
            eventually(() -> shows("Confirm I'm up"));
            fx(() -> shell.setConnectionState(false));
            eventually(() -> shows("Offline"));
            fx(() -> shell.setConnectionState(true));
            eventually(() -> shows("Live"));
        }

        @Test void everyNavigationPageRenders() {
            for (String page : java.util.List.of("Dashboard", "Agent", "New Alarm", "Tasks", "Insights", "Recommendations",
                    "History", "Settings")) {
                go(page);
                assertThat(all(n -> n instanceof ButtonBase && n.isVisible())).as(page).isNotEmpty();
            }
            click("Dark mode");
            assertThat(shell.isDark()).isTrue();
            click("Light mode");
            assertThat(shell.isDark()).isFalse();
        }

        private static com.fasterxml.jackson.databind.JsonNode json(ObjectMapper m, String s) {
            try { return m.readTree(s); } catch (Exception e) { throw new IllegalStateException(e); }
        }
    }
}
