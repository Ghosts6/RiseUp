package com.riseup.gui.api;

import com.fasterxml.jackson.databind.JsonNode;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** The JavaFX client's HTTP layer and the friendly error text every page shows in its toasts. */
class GuiApiClientTest {
    private MockWebServer server;
    private ApiClient api;

    @BeforeEach void start() throws Exception {
        server = new MockWebServer();
        server.start();
        api = new ApiClient(server.url("/").toString(), "dev-token");
    }

    @AfterEach void stop() throws Exception { server.shutdown(); }

    private void reply(int code, String body) {
        server.enqueue(new MockResponse().setResponseCode(code).setHeader("Content-Type", "application/json").setBody(body));
    }

    @Test void verbsSendJsonAndBearerToken() throws Exception {
        reply(200, "[{\"id\":1}]");
        assertThat(api.get("/api/alarms").get(0).path("id").asInt()).isEqualTo(1);
        RecordedRequest get = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(get.getHeader("Authorization")).isEqualTo("Bearer dev-token");
        assertThat(get.getPath()).isEqualTo("/api/alarms");

        reply(201, "{\"id\":2}");
        api.post("/api/alarms", Map.of("time", "07:00"));
        assertThat(server.takeRequest(5, TimeUnit.SECONDS).getBody().readUtf8()).isEqualTo("{\"time\":\"07:00\"}");

        reply(200, "");
        assertThat(api.patch("/api/prefs", null).isNull()).isTrue();
        assertThat(server.takeRequest(5, TimeUnit.SECONDS).getMethod()).isEqualTo("PATCH");

        reply(204, "");
        api.delete("/api/alarms/2");
        assertThat(server.takeRequest(5, TimeUnit.SECONDS).getMethod()).isEqualTo("DELETE");
        assertThat(api.base()).doesNotEndWith("/");
        assertThat(api.token()).isEqualTo("dev-token");
        assertThat(api.mapper()).isNotNull();
    }

    @Test void errorDetailBecomesTheMessage() {
        reply(422, "{\"detail\":\"Please enter time in HH:MM format\",\"code\":\"validation_error\",\"field\":\"time\"}");
        assertThatThrownBy(() -> api.post("/api/alarms", Map.of("time", "7")))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.getMessage()).isEqualTo("Please enter time in HH:MM format");
                    assertThat(e.statusCode()).isEqualTo(422);
                    assertThat(e.code()).isEqualTo("validation_error");
                });
    }

    @Test void messageFieldAndPlainTextAndEmptyBodies() {
        reply(500, "{\"message\":\"Internal\"}");
        assertThatThrownBy(() -> api.get("/x")).hasMessage("Internal");
        reply(502, "Bad gateway");
        assertThatThrownBy(() -> api.get("/x")).hasMessage("Bad gateway");
        reply(503, "");
        assertThatThrownBy(() -> api.get("/x")).hasMessage("Request failed (HTTP 503).");
        reply(400, "{not json");
        assertThatThrownBy(() -> api.get("/x")).hasMessage("{not json");
    }

    @Test void unreachableServerHasFriendlyText() throws Exception {
        server.shutdown();
        assertThatThrownBy(() -> api.get("/api/health")).isInstanceOfSatisfying(ApiException.class, e -> {
            assertThat(e.code()).isEqualTo("network");
            assertThat(e.userMessage()).isEqualTo("Can't reach the RiseUp server. Is it running?");
        });
    }

    @ParameterizedTest(name = "{0}")
    @CsvSource(delimiter = '|', value = {
            "Alarm cannot be disabled while ringing|This alarm is ringing. Answer the challenge to turn it off. You can’t dismiss it from the dashboard.",
            "Alarm is not ringing|That alarm isn’t ringing right now.",
            "Snooze limit reached|You’ve used all your snoozes. Finish the challenge to dismiss it.",
            "Cannot edit a running alarm|Finish or snooze the ringing alarm before editing it.",
            "{\"detail\":\"raw\"}|Something went wrong with that action. Try the challenge screen if the alarm is ringing.",
            "Maximum alarms reached|Maximum alarms reached"})
    void userMessagesAreHuman(String detail, String expected) {
        assertThat(new ApiException(detail).userMessage()).isEqualTo(expected);
    }

    @Test void exceptionConstructors() {
        ApiException wrapped = new ApiException("boom", new RuntimeException("cause"));
        assertThat(wrapped.statusCode()).isZero();
        assertThat(wrapped.userMessage()).isEqualTo("boom");
        assertThat(new ApiException(null, 0, null, null, null).userMessage()).isEqualTo("Something went wrong.");
    }
}
