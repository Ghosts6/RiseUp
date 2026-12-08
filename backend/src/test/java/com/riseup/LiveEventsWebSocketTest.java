package com.riseup;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.handler.TextWebSocketHandler;

/**
 * End-to-end Observer path: an alarm status change made over REST is pushed to a connected WebSocket client
 * (this is how the JavaFX dashboard receives live events).
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = "riseup.require-auth=true")
@ActiveProfiles("test")
@Import(TestSupport.TestClockConfig.class)
@DirtiesContext
class LiveEventsWebSocketTest {
    @LocalServerPort int port;
    @Autowired TestRestTemplate http;
    private final ObjectMapper mapper = new ObjectMapper();

    private WebSocketSession connect(String token, BlockingQueue<String> inbox, BlockingQueue<CloseStatus> closed) throws Exception {
        return new StandardWebSocketClient().execute(new TextWebSocketHandler() {
            @Override protected void handleTextMessage(WebSocketSession s, TextMessage m) { inbox.add(m.getPayload()); }
            @Override public void afterConnectionClosed(WebSocketSession s, CloseStatus status) { closed.add(status); }
        }, null, URI.create("ws://localhost:" + port + "/ws?token=" + token)).get(5, TimeUnit.SECONDS);
    }

    private JsonNode next(BlockingQueue<String> inbox, String type) throws Exception {
        for (int i = 0; i < 20; i++) {
            String raw = inbox.poll(5, TimeUnit.SECONDS);
            assertThat(raw).as("waiting for " + type).isNotNull();
            JsonNode n = mapper.readTree(raw);
            if (type.equals(n.path("type").asText())) return n;
        }
        throw new AssertionError("no " + type + " message");
    }

    @Test
    void helloPingAndAlarmEventsReachTheClient() throws Exception {
        BlockingQueue<String> inbox = new LinkedBlockingQueue<>();
        WebSocketSession ws = connect("test-token", inbox, new LinkedBlockingQueue<>());
        assertThat(next(inbox, "hello").get("user_id").asInt()).isPositive();
        ws.sendMessage(new TextMessage("ping"));
        assertThat(next(inbox, "pong")).isNotNull();

        HttpHeaders h = new HttpHeaders();
        h.setBearerAuth("test-token");
        h.setContentType(MediaType.APPLICATION_JSON);
        JsonNode alarm = mapper.readTree(http.postForObject("/api/alarms",
                new HttpEntity<>("{\"time\":\"07:00\",\"verification_task_type\":\"math\"}", h), String.class));
        http.postForObject("/api/alarms/" + alarm.get("id").asInt() + "/trigger", new HttpEntity<>("{}", h), String.class);

        boolean sawRinging = false;
        for (int i = 0; i < 10 && !sawRinging; i++) {
            String raw = inbox.poll(5, TimeUnit.SECONDS);
            if (raw == null) break;
            sawRinging = raw.contains("\"ringing\"");
        }
        assertThat(sawRinging).as("ringing event pushed over WebSocket").isTrue();
        ws.close();
    }

    @Test
    void badTokenIsRejected() throws Exception {
        BlockingQueue<CloseStatus> closed = new LinkedBlockingQueue<>();
        connect("wrong-token", new LinkedBlockingQueue<>(), closed);
        CloseStatus status = closed.poll(5, TimeUnit.SECONDS);
        assertThat(status).isNotNull();
        assertThat(status.getCode()).isEqualTo(CloseStatus.POLICY_VIOLATION.getCode());
    }
}
