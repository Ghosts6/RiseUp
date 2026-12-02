package com.riseup.eval;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.riseup.RiseUpApplication;
import com.riseup.agent.AgentChatService;
import com.riseup.ai.LLMClient;
import com.riseup.ai.LlmCallObserver;
import com.riseup.config.RiseUpProperties;
import com.riseup.repository.UserRepository;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import java.io.BufferedReader;
import java.io.FileDescriptor;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.Banner;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * KUMA evaluation entry point: {@code java -jar my-agent.jar --eval-session}.
 *
 * <p>One process is one Case. The backend's Spring context (no web server, fresh in-memory database,
 * scheduler off) is started once and one {@link EvalSession} handles every Input. Protocol: one JSON
 * line per Input on stdin ({@code id, input, otlp}); one JSON line per answer on stdout
 * ({@code id, output, telemetry_export_ok}). stdout carries only these lines; logs go to stderr.
 */
public final class EvalMain {
    private static final ObjectMapper JSON = new ObjectMapper();

    private EvalMain() {}

    public static void main(String[] args) {
        if (args.length != 1 || !"--eval-session".equals(args[0])) {
            System.err.println("Usage: java -jar my-agent.jar --eval-session");
            System.exit(2);
        }
        PrintStream protocolOut = new PrintStream(new FileOutputStream(FileDescriptor.out), true, StandardCharsets.UTF_8);
        System.setOut(System.err);
        int code;
        try (ConfigurableApplicationContext context = startBackend()) {
            code = run(context, System.in, protocolOut);
        } catch (Exception e) {
            System.err.println("Evaluation session failed: " + e);
            code = 1;
        }
        System.exit(code);
    }

    /** Starts the backend without a web server, on a private in-memory database with the scheduler off. */
    static ConfigurableApplicationContext startBackend() {
        String db = "jdbc:h2:mem:riseup_eval_" + UUID.randomUUID().toString().replace("-", "")
                + ";MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DEFAULT_NULL_ORDERING=HIGH;DB_CLOSE_DELAY=-1";
        // System properties outrank application.yml and environment defaults.
        System.setProperty("spring.datasource.url", db);
        System.setProperty("spring.datasource.driver-class-name", "org.h2.Driver");
        System.setProperty("spring.datasource.username", "sa");
        System.setProperty("spring.datasource.password", "");
        System.setProperty("riseup.enable-scheduler", "false");
        System.setProperty("spring.main.web-application-type", "none");
        System.setProperty("spring.jpa.show-sql", "false");
        System.setProperty("logging.level.root", "WARN");
        System.setProperty("logging.level.com.riseup", "WARN");
        System.setProperty("logging.level.org.hibernate.SQL", "WARN");
        return new SpringApplicationBuilder(RiseUpApplication.class)
                .web(WebApplicationType.NONE)
                .bannerMode(Banner.Mode.OFF)
                .logStartupInfo(false)
                .run();
    }

    /** Runs the JSON-line loop until EOF. Returns the process exit code. */
    static int run(ConfigurableApplicationContext context, InputStream in, PrintStream out) throws Exception {
        AgentChatService agent = context.getBean(AgentChatService.class);
        LLMClient llm = context.getBean(LLMClient.class);
        UserRepository users = context.getBean(UserRepository.class);
        String demoToken = context.getBean(RiseUpProperties.class).getDemoToken();
        int userId = users.findByApiToken(demoToken)
                .or(users::findFirstByOrderByIdAsc)
                .orElseThrow(() -> new IllegalStateException("Demo user was not created"))
                .getId();

        EvalSession session = new EvalSession(agent, userId);
        TracerRef current = new TracerRef();
        llm.setObserver(modelSpans(current));
        try {
            BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.isBlank()) {
                    continue;
                }
                JsonNode request = JSON.readTree(line);
                String id = request.path("id").asText();
                String input = request.path("input").asText("");
                String answer;
                boolean exported;
                try (EvalTelemetry telemetry = EvalTelemetry.fromSettings(request.get("otlp"))) {
                    current.tracer = telemetry.tracer();
                    answer = answerWithin(session, telemetry, input, turnTimeoutSeconds());
                    current.tracer = null;
                    exported = telemetry.delivered();
                    if (!exported) {
                        System.err.println("Trace export not confirmed; returning the actual answer.");
                    }
                }
                ObjectNode response = JSON.createObjectNode();
                response.put("id", id);
                response.put("output", answer);
                response.put("telemetry_export_ok", exported);
                out.println(JSON.writeValueAsString(response));
                out.flush();
                if (out.checkError()) {
                    throw new IllegalStateException("Response pipe closed");
                }
            }
        } finally {
            llm.setObserver(null);
        }
        return 0;
    }

    /**
     * Runs one turn with a time limit below the course runner's 120 s per-Input limit, so a slow model
     * produces an honest answer instead of killing the whole Case.
     */
    static String answerWithin(EvalSession session, EvalTelemetry telemetry, String input, long seconds)
            throws InterruptedException {
        java.util.concurrent.FutureTask<String> task = new java.util.concurrent.FutureTask<>(
                () -> telemetry.invokeAgent(input, () -> session.handle(input, telemetry.tracer())));
        Thread worker = new Thread(task, "eval-turn");
        worker.setDaemon(true);
        worker.start();
        try {
            return task.get(seconds, TimeUnit.SECONDS);
        } catch (java.util.concurrent.TimeoutException e) {
            task.cancel(true);
            String answer = "Sorry, I could not answer within " + seconds
                    + " seconds (the language model did not respond in time). Nothing was saved.";
            session.abandonTurn(input, answer);
            System.err.println("Eval turn timed out after " + seconds + " s");
            return answer;
        } catch (java.util.concurrent.ExecutionException e) {
            Throwable cause = e.getCause() == null ? e : e.getCause();
            return "Sorry, something went wrong while handling that request (" + cause.getClass().getSimpleName()
                    + ": " + cause.getMessage() + ").";
        }
    }

    static long turnTimeoutSeconds() {
        try {
            long v = Long.parseLong(System.getenv().getOrDefault("EVAL_TURN_TIMEOUT_SECONDS", "100"));
            return v > 0 && v < 115 ? v : 100;
        } catch (NumberFormatException e) {
            return 100;
        }
    }

    /** Records every real model call of the current Input as a gen_ai "chat" span. */
    private static LlmCallObserver modelSpans(TracerRef current) {
        return (task, provider, model, system, messages, output, error, start, end) -> {
            Tracer tracer = current.tracer;
            if (tracer == null) {
                return;
            }
            Span span = tracer.spanBuilder("chat " + model)
                    .setStartTimestamp(start, TimeUnit.NANOSECONDS)
                    .startSpan();
            span.setAttribute("gen_ai.operation.name", "chat");
            span.setAttribute("gen_ai.provider.name", provider);
            span.setAttribute("gen_ai.request.model", model);
            span.setAttribute("riseup.llm.task", task);
            span.setAttribute("gen_ai.input.messages", inputMessages(system, messages));
            if (output != null) {
                ArrayNode reply = JSON.createArrayNode();
                reply.addObject().put("role", "assistant").put("content", output);
                span.setAttribute("gen_ai.output.messages", reply.toString());
                span.setStatus(StatusCode.OK);
            } else {
                span.setStatus(StatusCode.ERROR, error == null ? "failed" : error.getClass().getSimpleName());
            }
            span.end(end, TimeUnit.NANOSECONDS);
        };
    }

    private static String inputMessages(String system, List<Map<String, String>> messages) {
        ArrayNode array = JSON.createArrayNode();
        if (system != null && !system.isBlank()) {
            array.addObject().put("role", "system").put("content", system);
        }
        if (messages != null) {
            for (Map<String, String> m : messages) {
                array.addObject().put("role", m.getOrDefault("role", "user")).put("content", m.getOrDefault("content", ""));
            }
        }
        return array.toString();
    }

    private static final class TracerRef {
        volatile Tracer tracer;
    }
}
