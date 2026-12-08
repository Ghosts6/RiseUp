package com.riseup.cli.commands;

import com.riseup.cli.ExitCodes;
import com.riseup.cli.api.ApiClient;
import com.riseup.cli.command.CommandRegistry;
import com.riseup.cli.command.Io;
import com.riseup.cli.format.JsonFormatter;
import com.riseup.cli.format.TableFormatter;
import com.riseup.cli.support.CliRun;
import com.riseup.cli.support.FakeBackend;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/** Flows that need a "terminal": clarification questions, confirmations with suggestions, JSON mode. */
class InteractiveCommandsTest {
    private FakeBackend api;
    private final CommandRegistry registry = new CommandRegistry();

    @BeforeEach void start() { api = new FakeBackend(); }
    @AfterEach void stop() { api.close(); }

    private CliRun exec(String stdin, boolean json, String name, String... args) {
        return CliRun.capture(stdin, () -> CommandRegistry.runBound(registry.bind(name, args, false),
                new ApiClient(api.url(), "t"), new Io(false, true, json ? new JsonFormatter() : new TableFormatter())));
    }

    @Test void remindAsksClarifyingQuestionThenSaves() {
        api.onSequence("POST /api/reminders/parse",
                "{\"status\":\"needs_clarification\",\"question\":\"What time?\"}",
                "{\"status\":\"ok\",\"draft\":{\"title\":\"Call mom\",\"due\":\"2026-11-09T18:00\"}}");
        api.on("POST /api/reminders?source=nl", "{\"id\":7,\"due_local\":\"2026-11-09 18:00\"}");
        CliRun r = exec("6pm\ny\n", false, "remind", "call mom tomorrow");
        assertThat(r.exit()).isZero();
        assertThat(r.out()).contains("What time?").contains("Reminder #7 scheduled for 2026-11-09 18:00");
        assertThat(api.last("POST", "/api/reminders/parse").body()).contains("call mom tomorrow 6pm");
    }

    @Test void remindGivesUpAfterTwoClarifications() {
        api.on("POST /api/reminders/parse", "{\"status\":\"needs_clarification\",\"question\":\"Which day?\"}");
        CliRun r = exec("soon\nlater\n", false, "remind", "call mom");
        assertThat(r.exit()).isEqualTo(ExitCodes.USAGE);
        assertThat(r.err()).contains("Still unclear: Which day?");
        assertThat(api.calls().stream().filter(c -> c.path().equals("/api/reminders/parse")).count()).isEqualTo(3);
    }

    @Test void remindPastTimeCanBeDeclined() {
        api.on("POST /api/reminders/parse", """
            {"status":"past_time","question":"That time has passed. Schedule for tomorrow instead?",
             "draft":{"title":"Stretch","due":null}}""");
        CliRun r = exec("n\n", false, "remind", "stretch at 6am");
        assertThat(r.out()).contains("Parsed: \"Stretch\" | ?").contains("Cancelled. Nothing saved.");
        assertThat(api.called("POST", "/api/reminders?source=nl")).isFalse();
    }

    @Test void remindDeclinedAtSave() {
        api.on("POST /api/reminders/parse", "{\"status\":\"ok\",\"draft\":{\"title\":\"x\",\"due\":\"2026-11-09T09:00\"}}");
        assertThat(exec("n\n", false, "remind", "x tomorrow").out()).contains("Cancelled. Nothing saved.");
    }

    @Test void remindPastTimeAccepted() {
        api.on("POST /api/reminders/parse", """
            {"status":"past_time","question":"Tomorrow instead?","draft":{"title":"Stretch","due":"2026-11-10T06:00"}}""");
        api.on("POST /api/reminders?source=nl", "{\"id\":8,\"due_local\":\"2026-11-10 06:00\"}");
        assertThat(exec("y\n", false, "remind", "stretch at 6am").out()).contains("Reminder #8");
    }

    private static final String PAST = """
        {"detail":"This time has passed. Set for tomorrow instead?","code":"validation_failed",
         "field":"due","suggestion":"2026-11-10T09:00"}""";

    @Test void taskAddOffersServerSuggestionForPastTimeAndRetries() {
        api.onSequence("POST /api/reminders", FakeBackend.status(422, PAST), "{\"id\":9,\"due_local\":\"2026-11-10 09:00\"}");
        CliRun r = exec("y\n", false, "task.add", "Pay rent", "2020-01-01 09:00");
        assertThat(r.out()).contains("This time has passed. Set for tomorrow instead? (2026-11-10 09:00) [Y/n]")
                .contains("Reminder #9 scheduled for 2026-11-10 09:00");
        assertThat(api.last("POST", "/api/reminders").body()).contains("\"due\":\"2026-11-10T09:00\"");
    }

    @Test void taskAddSuggestionDeclinedKeepsError() {
        api.on("POST /api/reminders", 422, PAST);
        CliRun r = exec("n\n", false, "task.add", "Pay rent", "2020-01-01 09:00");
        assertThat(r.exit()).isEqualTo(ExitCodes.ERROR);
        assertThat(r.err()).contains("HTTP 422: This time has passed");
    }

    @Test void agentChatJsonModeReturnsRawResponse() {
        api.on("POST /api/agent/chat", "{\"reply\":\"hi\",\"provider\":\"mock\"}");
        CliRun r = exec("", true, "agent.chat", "hello");
        assertThat(r.out()).contains("\"reply\" : \"hi\"").doesNotContain("agent>");
    }

    @Test void agentTodayJsonModeKeepsStructure() {
        api.on("GET /api/agent/briefing", "{\"summary\":\"Nothing today.\",\"alarms\":[],\"reminders\":[]}");
        assertThat(exec("", true, "agent.today").out()).contains("\"summary\" : \"Nothing today.\"");
        assertThat(exec("", false, "agent.today").out()).contains("Nothing today.");
    }

    @Test void interactiveConfirmRunsAgentAction() {
        api.on("POST /api/agent/chat", """
            {"reply":"Sure.","provider":"openai","proposed_action":{"tool":"create_reminder","args":{"text":"stretch"},
             "confirm_message":"Create reminder 'stretch'?"}}""");
        api.on("POST /api/agent/tools/execute", "{}");
        CliRun r = exec("y\n", false, "agent.chat", "remind me to stretch");
        assertThat(r.out()).contains("Create reminder 'stretch'? [y/N]").contains("Done.");
    }
}
