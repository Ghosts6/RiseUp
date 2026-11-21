package com.riseup.ai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import okhttp3.mockwebserver.MockResponse;
import okhttp3.mockwebserver.MockWebServer;
import okhttp3.mockwebserver.RecordedRequest;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Adapter tests for the real LLM providers. A local fake server stands in for api.anthropic.com /
 * api.openai.com so request shape, response handling and error mapping are checked without network or keys.
 */
class HttpProvidersTest {
    private static final ObjectMapper M = new ObjectMapper();
    private MockWebServer server;

    @BeforeEach void start() throws Exception { server = new MockWebServer(); server.start(); }
    @AfterEach void stop() throws Exception { server.shutdown(); }

    private void reply(int status, String json) {
        server.enqueue(new MockResponse().setResponseCode(status).setHeader("Content-Type", "application/json").setBody(json));
    }

    private JsonNode sentBody() throws Exception {
        RecordedRequest r = server.takeRequest(5, TimeUnit.SECONDS);
        assertThat(r).isNotNull();
        return M.readTree(r.getBody().readUtf8());
    }

    // ------------------------------------------------------------------ Claude (Anthropic SDK)

    @Nested class Claude {
        private HttpProviders.ClaudeProvider claude() {
            return new HttpProviders.ClaudeProvider("sk-test", "claude-sonnet-5", server.url("/").toString());
        }

        private String message(String stop, String... texts) {
            StringBuilder content = new StringBuilder();
            for (String t : texts) {
                if (content.length() > 0) content.append(',');
                content.append("{\"type\":\"text\",\"text\":").append(quote(t)).append('}');
            }
            return "{\"id\":\"msg_1\",\"type\":\"message\",\"role\":\"assistant\",\"model\":\"claude-sonnet-5\","
                    + "\"content\":[" + content + "],\"stop_reason\":\"" + stop + "\",\"stop_sequence\":null,"
                    + "\"usage\":{\"input_tokens\":3,\"output_tokens\":5}}";
        }

        private String quote(String s) {
            try { return M.writeValueAsString(s); } catch (Exception e) { throw new IllegalStateException(e); }
        }

        @Test void completeSendsModelSystemAndPromptAndJoinsTextBlocks() throws Exception {
            reply(200, message("end_turn", "{\"method\":", "\"sms\"}"));
            String text = claude().complete("Choose a method", "Reply with JSON");
            assertThat(text).isEqualTo("{\"method\":\"sms\"}");     // escaped quotes survive (the Stage 2 bug)
            RecordedRequest req = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(req.getPath()).isEqualTo("/v1/messages");
            assertThat(req.getHeader("x-api-key")).isEqualTo("sk-test");
            JsonNode body = M.readTree(req.getBody().readUtf8());
            assertThat(body.path("model").asText()).isEqualTo("claude-sonnet-5");
            assertThat(body.path("max_tokens").asLong()).isEqualTo(4096);
            assertThat(body.path("system").asText()).isEqualTo("Reply with JSON");
            assertThat(body.path("messages").get(0).path("role").asText()).isEqualTo("user");
            assertThat(body.path("output_config").path("effort").asText()).isEqualTo("low");
        }

        @Test void blankSystemIsOmitted() throws Exception {
            reply(200, message("end_turn", "hi"));
            claude().complete(null, " ");
            JsonNode body = sentBody();
            assertThat(body.has("system")).isFalse();
        }

        @Test void chatDropsLeadingAssistantTurnsAndBlankMessages() throws Exception {
            reply(200, message("end_turn", "Sure."));
            String text = claude().completeChat(java.util.Arrays.asList(
                    Map.of("role", "assistant", "content", "Welcome!"),     // must not open the conversation
                    null,
                    Map.of("role", "user", "content", "hi"),
                    Map.of("role", "assistant", "content", "hello"),
                    Map.of("role", "user", "content", "  "),
                    Map.of("role", "system", "content", "ignored role"),
                    Map.of("role", "user", "content", "set an alarm")), "sys");
            assertThat(text).isEqualTo("Sure.");
            JsonNode msgs = sentBody().path("messages");
            assertThat(msgs).hasSize(3);
            assertThat(msgs.get(0).path("role").asText()).isEqualTo("user");
            assertThat(msgs.get(1).path("role").asText()).isEqualTo("assistant");
            assertThat(msgs.get(2).path("content").toString()).contains("set an alarm");
        }

        @Test void chatWithoutUserMessageFailsBeforeCallingApi() {
            assertThatThrownBy(() -> claude().completeChat(List.of(Map.of("role", "assistant", "content", "hi")), null))
                    .isInstanceOf(LLMProviderError.class).hasMessageContaining("at least one user message");
            assertThatThrownBy(() -> claude().completeChat(null, null)).isInstanceOf(LLMProviderError.class);
            assertThat(server.getRequestCount()).isZero();
        }

        @Test void visionSendsImageBlockWithMediaType() throws Exception {
            reply(200, message("end_turn", "{\"present\":true}"));
            HttpProviders.ClaudeProvider c = claude();
            assertThat(c.supportsVision()).isTrue();
            c.completeWithImage("Is there a mug?", "sys", new byte[]{1, 2, 3}, "image/png");
            JsonNode blocks = sentBody().path("messages").get(0).path("content");
            assertThat(blocks.get(0).path("type").asText()).isEqualTo("image");
            assertThat(blocks.get(0).path("source").path("media_type").asText()).isEqualTo("image/png");
            assertThat(blocks.get(0).path("source").path("data").asText()).isEqualTo(Base64.getEncoder().encodeToString(new byte[]{1, 2, 3}));
            assertThat(blocks.get(1).path("text").asText()).isEqualTo("Is there a mug?");

            reply(200, message("end_turn", "ok"));
            c.completeWithImage("x", null, new byte[]{9}, "image/heic");                 // unknown → JPEG
            assertThat(sentBody().path("messages").get(0).path("content").get(0).path("source").path("media_type").asText())
                    .isEqualTo("image/jpeg");
        }

        @Test void refusalAndEmptyReplyAreErrors() {
            reply(200, message("refusal", "I can't help with that."));
            assertThatThrownBy(() -> claude().complete("x", null)).isInstanceOf(LLMProviderError.class)
                    .hasMessageContaining("declined");
            reply(200, message("max_tokens"));
            assertThatThrownBy(() -> claude().complete("x", null)).hasMessageContaining("no text (stop_reason=max_tokens)");
        }

        @Test void apiErrorsMapToProviderErrors() {
            reply(401, "{\"type\":\"error\",\"error\":{\"type\":\"authentication_error\",\"message\":\"invalid x-api-key\"}}");
            assertThatThrownBy(() -> claude().complete("x", null)).isInstanceOf(LLMProviderError.class)
                    .hasMessageContaining("Claude error 401");
        }

        @Test void unreachableServerIsRequestFailure() throws Exception {
            String url = server.url("/").toString();
            server.shutdown();
            assertThatThrownBy(() -> new HttpProviders.ClaudeProvider("k", "m", url).complete("x", null))
                    .isInstanceOf(LLMProviderError.class).hasMessageContaining("Claude request failed");
        }

        @Test void identity() {
            HttpProviders.ClaudeProvider c = new HttpProviders.ClaudeProvider("k", "claude-sonnet-5");
            assertThat(c.getName()).isEqualTo("claude");
            assertThat(c.label()).isEqualTo("claude:claude-sonnet-5");
        }
    }

    // ------------------------------------------------------------------ OpenAI (HttpClient)

    @Nested class OpenAI {
        private HttpProviders.OpenAIProvider openai() {
            return new HttpProviders.OpenAIProvider("sk-oa", "gpt-6-luna", server.url("/v1/chat/completions").toString());
        }

        private static final String OK = "{\"choices\":[{\"message\":{\"role\":\"assistant\",\"content\":\"{\\\"status\\\":\\\"ok\\\"}\"}}]}";

        @Test void completeUsesJsonModeAndLowTemperature() throws Exception {
            reply(200, OK);
            assertThat(openai().complete("parse this", "sys")).isEqualTo("{\"status\":\"ok\"}");
            RecordedRequest req = server.takeRequest(5, TimeUnit.SECONDS);
            assertThat(req.getHeader("Authorization")).isEqualTo("Bearer sk-oa");
            JsonNode body = M.readTree(req.getBody().readUtf8());
            assertThat(body.path("model").asText()).isEqualTo("gpt-6-luna");
            assertThat(body.path("response_format").path("type").asText()).isEqualTo("json_object");
            assertThat(body.path("temperature").asDouble()).isEqualTo(0.2);
            assertThat(body.path("messages")).hasSize(2);
            assertThat(body.path("messages").get(0).path("role").asText()).isEqualTo("system");
        }

        @Test void chatKeepsTurnsWithoutJsonMode() throws Exception {
            reply(200, OK);
            openai().completeChat(java.util.Arrays.asList(
                    Map.of("role", "user", "content", "hi"), null, Map.of("role", "assistant", "content", ""),
                    Map.of("role", "assistant", "content", "hello")), null);
            JsonNode body = sentBody();
            assertThat(body.has("response_format")).isFalse();
            assertThat(body.path("messages")).hasSize(2);
            assertThat(body.path("temperature").asDouble()).isEqualTo(0.45);
        }

        @Test void httpErrorsAndMissingContentAreProviderErrors() {
            reply(429, "{\"error\":{\"message\":\"Rate limit\"}}");
            assertThatThrownBy(() -> openai().complete("x", null)).isInstanceOf(LLMProviderError.class)
                    .hasMessageContaining("OpenAI error 429").hasMessageContaining("Rate limit");
            reply(200, "{\"choices\":[]}");
            assertThatThrownBy(() -> openai().completeChat(List.of(Map.of("role", "user", "content", "x")), null))
                    .hasMessageContaining("missing content");
            reply(200, "not json");
            assertThatThrownBy(() -> openai().complete("x", null)).hasMessageContaining("OpenAI request failed");
        }

        @Test void longErrorBodiesAreTruncated() {
            reply(500, "x".repeat(1000));
            assertThatThrownBy(() -> openai().complete("x", null))
                    .satisfies(e -> assertThat(e.getMessage().length()).isLessThan(300));
        }

        @Test void unreachableServer() throws Exception {
            HttpProviders.OpenAIProvider p = openai();
            server.shutdown();
            assertThatThrownBy(() -> p.completeChat(List.of(Map.of("role", "user", "content", "x")), null))
                    .hasMessageContaining("OpenAI chat failed");
            assertThat(new HttpProviders.OpenAIProvider("k", "m").getName()).isEqualTo("openai");
            assertThat(new HttpProviders.OpenAIProvider("k", "m").getModel()).isEqualTo("m");
        }
    }
}
