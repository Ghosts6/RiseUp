package com.riseup.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.riseup.repository.ReminderRepository;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;

/** Integration test of the KUMA JSON-line protocol over the real backend context (mock LLM). */
@SpringBootTest(
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {"riseup.llm-chat-provider=mock", "riseup.llm-parse-provider=mock"})
@ActiveProfiles("test")
@DirtiesContext(classMode = DirtiesContext.ClassMode.BEFORE_EACH_TEST_METHOD)
class EvalMainProtocolTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Autowired ConfigurableApplicationContext context;
    @Autowired ReminderRepository reminders;

    private List<JsonNode> run(String... lines) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        PrintStream out = new PrintStream(bytes, true, StandardCharsets.UTF_8);
        int code = EvalMain.run(context,
                new ByteArrayInputStream(String.join("\n", lines).getBytes(StandardCharsets.UTF_8)), out);
        assertThat(code).isZero();
        List<JsonNode> responses = new ArrayList<>();
        for (String line : bytes.toString(StandardCharsets.UTF_8).split("\n")) {
            responses.add(JSON.readTree(line)); // every stdout line must be JSON
        }
        return responses;
    }

    @Test
    void oneJsonLinePerInputWithMatchingIdsAndStateAcrossInputs() throws Exception {
        List<JsonNode> out = run(
                "{\"id\":\"a1\",\"input\":\"Remind me to call mom tomorrow at 9am\"}",
                "{\"id\":\"a2\",\"input\":\"yes\"}",
                "{\"id\":\"a3\",\"input\":\"How do wake challenges work?\"}");

        assertThat(out).extracting(n -> n.get("id").asText()).containsExactly("a1", "a2", "a3");
        assertThat(out).allSatisfy(n -> {
            assertThat(n.get("output").isTextual()).isTrue();
            assertThat(n.get("telemetry_export_ok").asBoolean()).isFalse(); // no OTLP settings given
        });
        assertThat(out.get(0).get("output").asText()).contains("Proposed action: create_reminder");
        assertThat(out.get(1).get("output").asText()).startsWith("Saved. Reminder #").contains("Call mom");
        assertThat(reminders.findAll()).hasSize(1);
    }

    @Test
    void declineSavesNothing() throws Exception {
        List<JsonNode> out = run(
                "{\"id\":\"1\",\"input\":\"Remind me to call mom tomorrow at 9am\"}",
                "{\"id\":\"2\",\"input\":\"cancel\"}");

        assertThat(out.get(1).get("output").asText()).contains("Nothing was saved");
        assertThat(reminders.findAll()).isEmpty();
    }

    @Test
    void blankLinesAreIgnoredAndEofEndsTheSession() throws Exception {
        List<JsonNode> out = run("", "{\"id\":\"9\",\"input\":\"What is on today?\"}", "");

        assertThat(out).hasSize(1);
        assertThat(out.get(0).get("id").asText()).isEqualTo("9");
        assertThat(out.get(0).get("output").asText()).startsWith("You have 0 alarms and 0 open tasks for today");
    }
}
