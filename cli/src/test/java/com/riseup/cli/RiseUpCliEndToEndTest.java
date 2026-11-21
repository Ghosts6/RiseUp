package com.riseup.cli;

import com.riseup.cli.support.CliRun;
import com.riseup.cli.support.FakeBackend;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import picocli.CommandLine;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Integration tests: real Picocli parsing → RiseUpCli subcommand → CommandRegistry → ConcreteCommands
 * → ApiClient (HTTP) → fake backend, then the formatted output and exit code are checked.
 */
class RiseUpCliEndToEndTest {
    private FakeBackend api;

    @BeforeEach void start() { api = new FakeBackend(); }
    @AfterEach void stop() { api.close(); }

    private CliRun run(String... args) { return runWithInput("", args); }

    private CliRun runWithInput(String stdin, String... args) {
        RiseUpCli.json = false; RiseUpCli.yes = false; RiseUpCli.server = null; RiseUpCli.token = null;
        List<String> all = new ArrayList<>(List.of("--server", api.url(), "--token", "test-token"));
        all.addAll(List.of(args));
        return CliRun.capture(stdin, () -> {
            CommandLine cli = new CommandLine(new RiseUpCli());
            RiseUpCli.enableHelp(cli);
            return cli.execute(all.toArray(String[]::new));
        });
    }

    private static final String ALARM = """
        {"id":3,"time":"07:30","label":"Morning","is_active":true,"verification_task_type":"math","snooze_count":1}""";

    // ---------------------------------------------------------------- general

    @Test void noSubcommandPrintsUsageAndExitsWithUsageCode() {
        CliRun r = run();
        assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
        assertThat(r.out()).contains("Usage: riseup").contains("alarm").contains("agent");
    }

    @Test void everySubcommandHasItsOwnHelp() {
        CliRun r = run("task", "add", "--help");
        assertThat(r.exit()).isZero();
        assertThat(r.out()).contains("Usage: riseup task add").contains("--due");
    }

    @Test void groupCommandWithoutVerbIsUsageError() {
        assertThat(run("alarm").exit()).isEqualTo(ExitCodes.USAGE);
        assertThat(run("task").exit()).isEqualTo(ExitCodes.USAGE);
    }

    @Test void unknownOptionIsRejectedByParser() {
        CliRun r = run("alarm", "list", "--bogus");
        assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
        assertThat(r.err()).contains("Unknown option");
    }

    @Test void tokenIsSentAsBearerHeader() {
        api.on("GET /api/health", "{\"status\":\"ok\"}");
        run("health");
        assertThat(api.last("GET", "/api/health").auth()).isEqualTo("Bearer test-token");
    }

    @Test void serverErrorBecomesErrorExitWithMessage() {
        api.on("GET /api/alarms", 500, "{\"detail\":\"boom\"}");
        CliRun r = run("alarm", "list");
        assertThat(r.exit()).isEqualTo(ExitCodes.ERROR);
        assertThat(r.err()).contains("HTTP 500").contains("boom");
    }

    @Test void unreachableServerGivesFriendlyError() {
        api.close();
        CliRun r = run("health");
        assertThat(r.exit()).isEqualTo(ExitCodes.ERROR);
        assertThat(r.err()).contains("Cannot reach RiseUp server");
    }

    @Test void jsonFlagPrintsRawJson() {
        api.on("GET /api/alarms", "[" + ALARM + "]");
        RiseUpCli.json = false;
        CliRun r = CliRun.capture("", () -> {
            CommandLine cli = new CommandLine(new RiseUpCli());
            return cli.execute("--server", api.url(), "--json", "alarm", "list");
        });
        RiseUpCli.json = false;
        assertThat(r.exit()).isZero();
        assertThat(r.out()).contains("\"time\" : \"07:30\"");
    }

    // ---------------------------------------------------------------- alarms (F01/F02)

    @Nested class Alarms {
        @Test void listRendersTable() {
            api.on("GET /api/alarms", "[" + ALARM + "]");
            CliRun r = run("alarm", "list");
            assertThat(r.exit()).isZero();
            assertThat(r.out()).contains("id | time | label").contains("3 | 07:30 | Morning");
        }

        @Test void emptyListSaysEmpty() {
            api.on("GET /api/alarms", "[]");
            assertThat(run("alarm", "list").out()).contains("(empty)");
        }

        @Test void addSendsDefaultsForOmittedOptions() {
            api.on("POST /api/alarms", ALARM);
            CliRun r = run("alarm", "add", "07:30");
            assertThat(r.exit()).isZero();
            assertThat(r.out()).contains("Alarm set for 07:30");
            String body = api.last("POST", "/api/alarms").body();
            assertThat(body).contains("\"label\":\"Alarm\"").contains("\"verification_task_type\":\"math\"")
                    .contains("\"repeat_pattern\":\"once\"").contains("\"snooze_enabled\":false")
                    .doesNotContain("custom_task_text");
        }

        @Test void addPassesAllOptions() {
            api.on("POST /api/alarms", ALARM);
            run("alarm", "add", "06:45", "--label", "Gym", "--task", "object_detection", "--repeat", "weekdays",
                    "--snooze", "--sound", "Radar", "--vibration", "strong", "--custom-text", "coffee mug");
            String body = api.last("POST", "/api/alarms").body();
            assertThat(body).contains("\"time\":\"06:45\"", "\"label\":\"Gym\"", "\"verification_task_type\":\"object_detection\"",
                    "\"repeat_pattern\":\"weekdays\"", "\"snooze_enabled\":true", "\"sound\":\"Radar\"",
                    "\"vibration\":\"strong\"", "\"custom_task_text\":\"coffee mug\"");
        }

        @Test void addValidationErrorFromApiIsReported() {
            api.on("POST /api/alarms", 422, "{\"detail\":\"Maximum of 20 alarms reached\"}");
            CliRun r = run("alarm", "add", "07:00");
            assertThat(r.exit()).isEqualTo(ExitCodes.ERROR);
            assertThat(r.err()).contains("HTTP 422").contains("Maximum of 20 alarms");
        }

        @Test void editSendsOnlyChangedFields() {
            api.on("PATCH /api/alarms/3", ALARM);
            CliRun r = run("alarm", "edit", "3", "--time", "06:30", "--no-snooze");
            assertThat(r.out()).contains("Alarm updated.");
            String body = api.last("PATCH", "/api/alarms/3").body();
            assertThat(body).isEqualTo("{\"time\":\"06:30\",\"snooze_enabled\":false}");
        }

        @Test void editWithoutChangesIsUsageError() {
            CliRun r = run("alarm", "edit", "3");
            assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
            assertThat(r.err()).contains("Nothing to change");
            assertThat(api.calls()).isEmpty();
        }

        @Test void deleteWithoutConfirmationIsCancelled() {
            CliRun r = run("alarm", "delete", "3");
            assertThat(r.out()).contains("Cancelled.");
            assertThat(api.called("DELETE", "/api/alarms/3")).isFalse();
        }

        @Test void deleteWithYesDeletes() {
            api.on("DELETE /api/alarms/3", "");
            CliRun r = run("-y", "alarm", "delete", "3");
            RiseUpCli.yes = false;
            assertThat(r.exit()).isZero();
            assertThat(r.out()).contains("Alarm 3 deleted.");
            assertThat(api.called("DELETE", "/api/alarms/3")).isTrue();
        }

        @Test void toggleOnOffAndFlip() {
            api.on("POST /api/alarms/3/toggle", ALARM);
            assertThat(run("alarm", "toggle", "3", "--on").out()).contains("Alarm 3 enabled.");
            assertThat(api.last("POST", "/api/alarms/3/toggle").body()).isEqualTo("{\"active\":true}");
            run("alarm", "toggle", "3", "--off");
            assertThat(api.last("POST", "/api/alarms/3/toggle").body()).isEqualTo("{\"active\":false}");
            api.on("POST /api/alarms/3/toggle", "{\"id\":3,\"is_active\":false}");
            assertThat(run("alarm", "toggle", "3").out()).contains("Alarm 3 disabled.");
            assertThat(api.last("POST", "/api/alarms/3/toggle").body()).isEqualTo("{\"active\":null}");
        }

        @Test void triggerShowsMathChallengeWithAnswerHint() {
            api.on("POST /api/alarms/3/trigger", ALARM);
            api.on("GET /api/alarms/3/challenge", """
                {"alarm_id":3,"challenge":{"type":"math","question":"7 + 5 = ?","input":"text"}}""");
            CliRun r = run("alarm", "trigger", "3");
            assertThat(r.out()).contains("Alarm is ringing!").contains("Challenge (math): 7 + 5 = ?")
                    .contains("riseup alarm verify 3 --answer <value>");
        }

        @Test void challengeListsTriviaChoices() {
            api.on("GET /api/alarms/3/challenge", """
                {"alarm_id":3,"challenge":{"type":"trivia","question":"Capital of Canada?","choices":["Toronto","Ottawa"]}}""");
            CliRun r = run("alarm", "challenge", "3");
            assertThat(r.out()).contains("[0] Toronto").contains("[1] Ottawa");
        }

        @Test void challengeHintsForPhotoAndCustomTasks() {
            api.on("GET /api/alarms/3/challenge", """
                {"alarm_id":3,"challenge":{"type":"object_detection","question":"Photo of a mug","input":"photo"}}""");
            assertThat(run("alarm", "challenge", "3").out()).contains("--photo <file.jpg|file.png>");
            api.on("GET /api/alarms/3/challenge", """
                {"alarm_id":3,"challenge":{"type":"custom","question":"Drink water"}}""");
            assertThat(run("alarm", "challenge", "3").out()).contains("riseup alarm verify 3 --done");
        }

        @Test void verifyCorrectAnswerShowsCheckIn() {
            api.on("GET /api/alarms/3/challenge", "{\"alarm_id\":3,\"challenge\":{\"type\":\"math\",\"input\":\"text\"}}");
            api.on("POST /api/alarms/3/verify", "{\"success\":true,\"message\":\"Correct!\",\"checkin_at\":\"07:40\"}");
            CliRun r = run("alarm", "verify", "3", "--answer", "12");
            assertThat(r.exit()).isZero();
            assertThat(r.out()).contains("Correct! Check-in at 07:40.");
            assertThat(api.last("POST", "/api/alarms/3/verify").body()).isEqualTo("{\"answer\":\"12\",\"completed\":false}");
        }

        @Test void verifyWrongAnswerExitsWithErrorAndNewChallenge() {
            api.on("GET /api/alarms/3/challenge", "{\"alarm_id\":3,\"challenge\":{\"type\":\"math\",\"input\":\"text\"}}");
            api.on("POST /api/alarms/3/verify", """
                {"success":false,"message":"Wrong answer.","alarm_id":3,"challenge":{"type":"math","question":"9 + 1 = ?"}}""");
            CliRun r = run("alarm", "verify", "3", "--answer", "1");
            assertThat(r.exit()).isEqualTo(ExitCodes.ERROR);
            assertThat(r.out()).contains("Wrong answer.").contains("9 + 1 = ?");
        }

        @Test void verifyCustomTaskWithDone() {
            api.on("GET /api/alarms/3/challenge", "{\"alarm_id\":3,\"challenge\":{\"type\":\"custom\"}}");
            api.on("POST /api/alarms/3/verify", "{\"success\":true,\"message\":\"Nice.\"}");
            assertThat(run("alarm", "verify", "3", "--done").out()).contains("Nice.");
            assertThat(api.last("POST", "/api/alarms/3/verify").body()).isEqualTo("{\"answer\":null,\"completed\":true}");
        }

        @Test void verifyWithoutAnswerIsUsageError() {
            api.on("GET /api/alarms/3/challenge", "{\"alarm_id\":3,\"challenge\":{\"type\":\"math\",\"input\":\"text\"}}");
            CliRun r = run("alarm", "verify", "3");
            assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
            assertThat(r.err()).contains("Pass --answer");
        }

        @Test void photoChallengeRequiresPhoto() {
            api.on("GET /api/alarms/3/challenge", "{\"alarm_id\":3,\"challenge\":{\"type\":\"object_detection\",\"input\":\"photo\"}}");
            CliRun r = run("alarm", "verify", "3", "--answer", "mug");
            assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
            assertThat(r.err()).contains("This is a photo challenge");
        }

        @Test void photoChallengeUploadsBase64Image(@TempDir Path dir) throws Exception {
            Path jpg = dir.resolve("mug.jpg");
            Files.write(jpg, new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 1, 2, 3});
            api.on("GET /api/alarms/3/challenge", "{\"alarm_id\":3,\"challenge\":{\"type\":\"object_detection\",\"input\":\"photo\"}}");
            api.on("POST /api/alarms/3/verify", "{\"success\":true,\"message\":\"Looks like a coffee mug.\"}");
            CliRun r = run("alarm", "verify", "3", "--photo", jpg.toString());
            assertThat(r.exit()).isZero();
            assertThat(r.out()).contains("Looks like a coffee mug.");
            assertThat(api.last("POST", "/api/alarms/3/verify").body()).contains("\"image_base64\":\"/9j/4AECAw==\"");
        }

        @Test void photoThatIsNotAnImageIsRejectedBeforeUpload(@TempDir Path dir) throws Exception {
            Path txt = dir.resolve("notes.txt");
            Files.writeString(txt, "hello world");
            api.on("GET /api/alarms/3/challenge", "{\"alarm_id\":3,\"challenge\":{\"type\":\"object_detection\",\"input\":\"photo\"}}");
            CliRun r = run("alarm", "verify", "3", "--photo", txt.toString());
            assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
            assertThat(r.err()).contains("Only JPEG or PNG");
            assertThat(api.called("POST", "/api/alarms/3/verify")).isFalse();
        }

        @Test void snoozeReportsCount() {
            api.on("POST /api/alarms/3/snooze", ALARM);
            assertThat(run("alarm", "snooze", "3").out()).contains("Snoozed (1 used)");
        }
    }

    // ---------------------------------------------------------------- check-in / escalation (F03-F05, F14)

    @Nested class CheckinAndEscalation {
        @Test void checkinConfirmAndList() {
            api.on("POST /api/checkins/confirm", "{\"message\":\"Thanks, you're up.\"}");
            assertThat(run("checkin", "confirm").out()).contains("Thanks, you're up.");
            api.on("GET /api/checkins", "[{\"id\":1,\"status\":\"confirmed\"}]");
            assertThat(run("checkin", "list").out()).contains("1 | confirmed");
        }

        @Test void explainShowsAiDecisionDetails() {
            api.on("GET /api/escalations/9", """
                {"id":9,"at":"2026-11-08T07:31","method":"sms","confidence":0.82,"reasoning":"SMS worked before",
                 "decided_by":"llm:claude","fallback_used":false,"trigger":"verification_timeout","attempt":1,
                 "outcome":"acknowledged","response_time_seconds":42.4,"error":null}""");
            CliRun r = run("escalation", "explain", "9");
            assertThat(r.out()).contains("Escalation #9").contains("Method chosen : sms").contains("Confidence: 0.82")
                    .contains("Decided by    : llm:claude").contains("Fallback used: no")
                    .contains("Outcome       : acknowledged after 42 s");
        }

        @Test void explainFallbackWithError() {
            api.on("GET /api/escalations/4", """
                {"id":4,"method":null,"confidence":null,"decided_by":"rules","fallback_used":true,"outcome":"failed","error":"timeout"}""");
            CliRun r = run("escalation", "explain", "4");
            assertThat(r.out()).contains("Method chosen : none").contains("Confidence: n/a")
                    .contains("Fallback used: yes").contains("failed (timeout)");
        }

        @Test void statusShowsChain() {
            api.on("GET /api/alarms/3/escalation", """
                {"alarm_id":3,"status":"escalating","attempts":[{"method":"sms","status":"sent"},{"method":"call","status":"failed"}]}""");
            assertThat(run("escalation", "status", "3").out()).contains("Alarm 3 is escalating").contains("sms (sent) -> call (failed)");
            api.on("GET /api/alarms/3/escalation", "{\"alarm_id\":3,\"status\":\"idle\",\"attempts\":[]}");
            assertThat(run("escalation", "status", "3").out()).contains("Escalation chain: none");
        }

        @Test void listAndAcknowledge() {
            api.on("GET /api/escalations", "[{\"id\":9,\"method\":\"sms\"}]");
            assertThat(run("escalation", "list").out()).contains("9 | sms");
            api.on("POST /api/escalations/acknowledge", "{\"ok\":true}");
            assertThat(run("escalation", "ack").out()).contains("Escalation stopped.");
            assertThat(api.last("POST", "/api/escalations/acknowledge").body()).isEqualTo("{\"via\":\"cli\"}");
        }
    }

    // ---------------------------------------------------------------- prefs / contacts (F06)

    @Nested class PrefsAndContacts {
        @Test void showPrintsNestedPrefs() {
            api.on("GET /api/prefs", "{\"enabled_channels\":[\"sms\",\"call\"],\"quiet_hours\":{\"start\":\"22:00\"},\"contacts\":[]}");
            CliRun r = run("prefs", "show");
            assertThat(r.out()).contains("enabled_channels : sms, call").contains("quiet_hours :").contains("start : 22:00")
                    .contains("contacts : (none)");
        }

        @Test void setBuildsBodyFromAllOptions() {
            api.on("PATCH /api/prefs", "{}");
            CliRun r = run("prefs", "set", "--channels", "sms,push", "--order", "sms,call", "--notify", "push",
                    "--quiet", "22:00-07:00", "--checkin", "--checkin-delay", "10", "--default-task", "trivia",
                    "--phone", "+14165550123", "--timezone", "America/Toronto", "--name", "Kia", "--email", "k@example.com");
            assertThat(r.out()).contains("Preferences saved.");
            assertThat(api.last("PATCH", "/api/prefs").body()).contains(
                    "\"enabled_channels\":[\"sms\",\"push\"]", "\"escalation_order\":[\"sms\",\"call\"]",
                    "\"quiet_hours_start\":\"22:00\"", "\"quiet_hours_end\":\"07:00\"", "\"checkin_enabled\":true",
                    "\"checkin_delay_minutes\":10", "\"default_task_type\":\"trivia\"", "\"timezone\":\"America/Toronto\"");
        }

        @Test void quietOffClearsHours() {
            api.on("PATCH /api/prefs", "{}");
            run("prefs", "set", "--quiet", "off");
            assertThat(api.last("PATCH", "/api/prefs").body()).isEqualTo("{\"quiet_hours_start\":null,\"quiet_hours_end\":null}");
        }

        @Test void malformedQuietHoursIsUsageError() {
            CliRun r = run("prefs", "set", "--quiet", "late");
            assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
            assertThat(r.err()).contains("22:00-07:00");
        }

        @Test void setWithNothingIsUsageError() {
            assertThat(run("prefs", "set").exit()).isEqualTo(ExitCodes.USAGE);
        }

        @Test void testChannelReportsVerdict() {
            api.on("POST /api/prefs/test", "{\"success\":true,\"channel\":\"sms\",\"detail\":\"mock sent\"}");
            assertThat(run("prefs", "test", "sms").out()).contains("Test sms sent: mock sent");
            api.on("POST /api/prefs/test", "{\"success\":false,\"channel\":\"call\",\"detail\":\"no number\"}");
            assertThat(run("prefs", "test", "call").out()).contains("Test call FAILED: no number");
        }

        @Test void contactLifecycle() {
            api.on("POST /api/contacts", "{\"id\":5,\"consent_link\":\"http://x/consent/abc\"}");
            CliRun added = run("contact", "add", "Mom", "+15551212");
            assertThat(added.out()).contains("Contact #5 added").contains("http://x/consent/abc");
            assertThat(api.last("POST", "/api/contacts").body()).contains("\"name\":\"Mom\"").contains("\"phone\":\"+15551212\"");

            api.on("GET /api/contacts", "[{\"id\":5,\"name\":\"Mom\"}]");
            assertThat(run("contact", "list").out()).contains("5 | Mom");
            api.on("POST /api/contacts/5/test", "{\"success\":true,\"detail\":\"ok\"}");
            assertThat(run("contact", "test", "5").out()).contains("Test message sent: ok");
            api.on("DELETE /api/contacts/5", "");
            assertThat(run("contact", "remove", "5").out()).contains("Contact 5 removed.");
        }

        @Test void invalidPhoneFromApiIsShown() {
            api.on("POST /api/contacts", 422, "{\"detail\":\"Enter a valid phone number, e.g. +14165550123\"}");
            CliRun r = run("contact", "add", "Bad", "123");
            assertThat(r.exit()).isEqualTo(ExitCodes.ERROR);
            assertThat(r.err()).contains("Enter a valid phone number");
        }
    }

    // ---------------------------------------------------------------- reminders (F07-F10)

    @Nested class Reminders {
        private static final String REMINDER = "{\"id\":11,\"title\":\"Buy milk\",\"due_local\":\"2026-11-09 09:00\"}";

        @Test void remindParsesAndSavesOnDefaultConfirmation() {
            api.on("POST /api/reminders/parse", """
                {"status":"ok","draft":{"title":"Call mom","due":"2026-11-09T09:00"}}""");
            api.on("POST /api/reminders?source=nl", REMINDER);
            CliRun r = run("remind", "call", "mom", "tomorrow", "at", "9am");
            assertThat(r.exit()).isZero();
            assertThat(r.out()).contains("Parsed: \"Call mom\" | 2026-11-09 09:00").contains("Reminder #11 scheduled");
            assertThat(api.last("POST", "/api/reminders/parse").body()).contains("call mom tomorrow at 9am");
        }

        @Test void remindFailedParseIsUsageError() {
            api.on("POST /api/reminders/parse", "{\"status\":\"failed\",\"message\":\"Could not understand that.\"}");
            CliRun r = run("remind", "asdf");
            assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
            assertThat(r.err()).contains("Could not understand that.");
        }

        @Test void remindNeedingClarificationFailsWhenNotInteractive() {
            api.on("POST /api/reminders/parse", "{\"status\":\"needs_clarification\",\"question\":\"What time?\"}");
            CliRun r = run("remind", "call", "mom");
            assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
            assertThat(r.err()).contains("What time?");
            assertThat(api.called("POST", "/api/reminders?source=nl")).isFalse();
        }

        @Test void taskAddNormalisesFriendlyDue() {
            api.on("POST /api/reminders", REMINDER);
            CliRun r = run("task", "add", "--title", "Buy milk", "--due", "2026-11-09 09:00", "--priority", "high",
                    "--category", "errand", "--notes", "2%");
            assertThat(r.out()).contains("Reminder #11 scheduled for 2026-11-09 09:00");
            assertThat(api.last("POST", "/api/reminders").body()).contains("\"due\":\"2026-11-09 09:00\"",
                    "\"priority\":\"high\"", "\"category\":\"errand\"", "\"repeat_pattern\":\"none\"", "\"notes\":\"2%\"");
        }

        @Test void taskAddRequiresTitleAndDue() {
            CliRun r = run("task", "add", "--title", "Buy milk");
            assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
            assertThat(r.err()).contains("--title and --due are required");
        }

        @Test void taskAddRejectsUnknownDueWording() {
            CliRun r = run("task", "add", "--title", "x", "--due", "next blue moon");
            assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
            assertThat(r.err()).contains("Unrecognised --due");
        }

        @Test void taskAddPastTimeWithoutConfirmationSurfacesApiError() {
            api.on("POST /api/reminders", 422, "{\"detail\":\"Due time is in the past\"}");
            CliRun r = run("task", "add", "--title", "x", "--due", "2020-01-01 09:00");
            assertThat(r.exit()).isEqualTo(ExitCodes.ERROR);
            assertThat(r.err()).contains("in the past");
        }

        @Test void taskListBuildsFilters() {
            api.on("GET /api/reminders?status=open", "[" + REMINDER + "]");
            assertThat(run("task", "list").out()).contains("11 | Buy milk");
            api.on("GET /api/reminders?category=work&priority=high", "[]");
            run("task", "list", "--status", "all", "--category", "work", "--priority", "high");
            assertThat(api.called("GET", "/api/reminders?category=work&priority=high")).isTrue();
            api.on("GET /api/reminders?status=done&category=home", "[]");
            run("task", "list", "--status", "done", "--category", "home");
            assertThat(api.called("GET", "/api/reminders?status=done&category=home")).isTrue();
        }

        @Test void taskEditWithScopeAndNothingToChange() {
            api.on("PATCH /api/reminders/11?scope=series", REMINDER);
            assertThat(run("task", "edit", "11", "--title", "Buy oat milk", "--scope", "series").out()).contains("Reminder updated.");
            assertThat(api.last("PATCH", "/api/reminders/11").body()).isEqualTo("{\"title\":\"Buy oat milk\"}");
            assertThat(run("task", "edit", "11").exit()).isEqualTo(ExitCodes.USAGE);
        }

        @Test void taskEditNormalisesDue() {
            api.on("PATCH /api/reminders/11?scope=this", REMINDER);
            run("task", "edit", "11", "--due", "2026-12-01 10:00");
            assertThat(api.last("PATCH", "/api/reminders/11").body()).isEqualTo("{\"due\":\"2026-12-01 10:00\"}");
        }

        @Test void taskDoneSnoozeDelete() {
            api.on("POST /api/reminders/11/complete", REMINDER);
            assertThat(run("task", "done", "11", "--already").out()).contains("Done: Buy milk.");
            assertThat(api.last("POST", "/api/reminders/11/complete").body()).isEqualTo("{\"already_done\":true}");

            api.on("POST /api/reminders/11/snooze", REMINDER);
            assertThat(run("task", "snooze", "11", "15").out()).contains("Snoozed until 2026-11-09 09:00.");
            assertThat(api.last("POST", "/api/reminders/11/snooze").body()).isEqualTo("{\"minutes\":15}");
            run("task", "snooze", "11", "--minutes", "5");
            assertThat(api.last("POST", "/api/reminders/11/snooze").body()).isEqualTo("{\"minutes\":5}");
            run("task", "snooze", "11");
            assertThat(api.last("POST", "/api/reminders/11/snooze").body()).isEqualTo("{\"minutes\":null}");

            assertThat(run("task", "delete", "11").out()).contains("Cancelled.");
            api.on("DELETE /api/reminders/11", "");
            assertThat(run("-y", "task", "delete", "11").out()).contains("Reminder 11 deleted.");
            RiseUpCli.yes = false;
        }

        @Test void priorityPreviewShowsWhoDecided() {
            api.on("GET /api/reminders/priority-preview", """
                {"order":[{"id":11,"title":"Buy milk"}],"reasoning":"due first","decided_by":"llm:claude","fallback_used":false}""");
            assertThat(run("task", "priority-preview").out()).contains("Why: due first").contains("Decided by: llm:claude");
            api.on("GET /api/reminders/priority-preview", """
                {"order":[],"reasoning":"rules","decided_by":"rules","fallback_used":true}""");
            assertThat(run("task", "priority-preview").out()).contains("Decided by: rule-based fallback");
        }
    }

    // ---------------------------------------------------------------- insights / history (F11-F14)

    @Nested class InsightsAndHistory {
        @Test void profileShowAndRecompute() {
            api.on("GET /api/profile", "{\"avg_wake\":\"07:05\",\"escalation_success\":{\"sms\":0.8}}");
            assertThat(run("profile", "show").out()).contains("avg_wake : 07:05").contains("sms : 0.8");
            api.on("POST /api/profile/recompute", "{}");
            assertThat(run("profile", "recompute").out()).contains("Profile recomputed.");
        }

        @Test void statsDefaultsTo30Days() {
            api.on("GET /api/stats?range=30d", "{\"range\":\"30d\"}");
            assertThat(run("stats").exit()).isZero();
            api.on("GET /api/stats?range=7d", "{\"range\":\"7d\"}");
            assertThat(run("stats", "--range", "7d").out()).contains("range : 7d");
        }

        @Test void recommendGenerateApplyDismiss() {
            api.on("POST /api/recommendations/generate", "{\"message\":\"2 ideas\",\"items\":[{\"id\":1,\"title\":\"Move alarm\"}]}");
            assertThat(run("recommend").out()).contains("2 ideas").contains("riseup recommend --apply <#>");
            api.on("POST /api/recommendations/generate", "{\"message\":\"Nothing new\",\"items\":[]}");
            assertThat(run("recommend").out()).contains("Nothing new").doesNotContain("--apply");
            api.on("POST /api/recommendations/1/accept", "{\"title\":\"Move alarm\"}");
            assertThat(run("recommend", "--apply", "1").out()).contains("Applied: Move alarm");
            api.on("POST /api/recommendations/1/dismiss", "{\"title\":\"Move alarm\"}");
            assertThat(run("recommend", "--dismiss", "1").out()).contains("Dismissed: Move alarm");
        }

        @Test void historyFiltersAndPaging() {
            api.on("GET /api/history?page=2&type=escalation&since=7d",
                    "{\"page\":2,\"pages\":3,\"total\":25,\"items\":[{\"type\":\"escalation\",\"ref\":9}]}");
            CliRun r = run("history", "--type", "escalation", "--since", "7d", "--page", "2");
            assertThat(r.out()).contains("Page 2/3 (25 events)").contains("escalation | 9");
        }

        @Test void historyRejectsUnknownType() {
            CliRun r = run("history", "--type", "weather");
            assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
            assertThat(r.err()).contains("--type must be");
        }
    }

    // ---------------------------------------------------------------- agent (F15/F16)

    @Nested class Agent {
        @Test void todayBriefing() {
            api.on("GET /api/agent/briefing", """
                {"summary":"1 alarm and 1 task today.","alarms":[{"time":"07:30","label":"Morning"}],
                 "reminders":[{"due_local":"09:00","title":"Buy milk"}]}""");
            CliRun r = run("agent", "today");
            assertThat(r.out()).contains("1 alarm and 1 task today.").contains("alarm  07:30  Morning").contains("task   09:00  Buy milk");
        }

        @Test void oneShotChatWithoutAction() {
            api.on("POST /api/agent/chat", "{\"reply\":\"You have 2 alarms.\",\"provider\":\"openai\"}");
            CliRun r = run("agent", "chat", "how", "many", "alarms?");
            assertThat(r.out()).contains("agent> You have 2 alarms.   [openai]");
            assertThat(api.last("POST", "/api/agent/chat").body()).contains("\"message\":\"how many alarms?\"");
        }

        @Test void proposedActionIsNotRunWithoutConfirmation() {
            api.on("POST /api/agent/chat", """
                {"reply":"I can set that.","provider":"openai","proposed_action":{"tool":"create_alarm",
                 "args":{"time":"06:45"},"confirm_message":"Create alarm at 06:45?"}}""");
            CliRun r = run("agent", "chat", "set an alarm for 6:45");
            assertThat(r.out()).contains("Proposed action: create_alarm").contains("Not run. Nothing saved.");
            assertThat(api.called("POST", "/api/agent/tools/execute")).isFalse();
        }

        @Test void proposedActionRunsWhenConfirmed() {
            api.on("POST /api/agent/chat", """
                {"reply":"I can set that.","provider":"openai","proposed_action":{"tool":"create_alarm","args":{"time":"06:45"}}}""");
            api.on("POST /api/agent/tools/execute", "{\"message\":\"Alarm set for 06:45.\"}");
            CliRun r = run("-y", "agent", "chat", "set an alarm for 6:45");
            RiseUpCli.yes = false;
            assertThat(r.out()).contains("Alarm set for 06:45.");
            assertThat(api.last("POST", "/api/agent/tools/execute").body())
                    .contains("\"tool\":\"create_alarm\"").contains("\"args\":{\"time\":\"06:45\"}");
        }

        @Test void interactiveSessionKeepsHistoryUntilExit() throws Exception {
            api.on("POST /api/agent/chat", "{\"reply\":\"ok\",\"provider\":\"mock\"}");
            CliRun r = runWithInput("hello\nwhat's on today?\nexit\n", "agent", "chat");
            assertThat(r.exit()).isZero();
            assertThat(r.out()).contains("RiseUp Agent.");
            long chats = api.calls().stream().filter(c -> c.path().equals("/api/agent/chat")).count();
            assertThat(chats).isEqualTo(2);
            var last = new com.fasterxml.jackson.databind.ObjectMapper().readTree(api.last("POST", "/api/agent/chat").body());
            assertThat(last.path("message").asText()).isEqualTo("what's on today?");
            assertThat(last.path("history")).hasSize(2);
            assertThat(last.path("history").get(0).path("role").asText()).isEqualTo("user");
            assertThat(last.path("history").get(0).path("content").asText()).isEqualTo("hello");
            assertThat(last.path("history").get(1).path("role").asText()).isEqualTo("assistant");
            assertThat(last.path("history").get(1).path("content").asText()).isEqualTo("ok");
        }

        @Test void interactiveSessionEndsAtEndOfInput() {
            CliRun r = runWithInput("", "agent", "chat");
            assertThat(r.exit()).isZero();
            assertThat(api.calls()).isEmpty();
        }
    }
}
