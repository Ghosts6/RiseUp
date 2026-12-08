package com.riseup.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.riseup.agent.AgentChatService;
import com.riseup.ai.LLMProviderError;
import com.riseup.error.DomainException;
import io.opentelemetry.api.trace.Span;
import io.opentelemetry.api.trace.StatusCode;
import io.opentelemetry.api.trace.Tracer;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * One chat session of RiseUp Agent for a whole KUMA Case: keeps the conversation history and the
 * last proposed action between Inputs, exactly like the GUI Agent page does, and turns each reply
 * into plain text. A proposal is only executed after an explicit confirmation from the user.
 */
public final class EvalSession {
    private static final ObjectMapper JSON = new ObjectMapper();
    /** Starts like a confirmation ("Yes, confirm that reminder.", "Sure, go ahead", "Please save it"). */
    private static final Pattern CONFIRM = Pattern.compile(
            "^(yes|yep|yeah|yup|y|sure|ok|okay|confirm|confirmed|correct|right|perfect|great"
                    + "|go ahead|do it|please (do|confirm|save|go ahead|add|create)|sounds good|looks good"
                    + "|save it|that's right|that is right)\\b.*");
    /** Words that turn a "yes" into a change request or a question, which goes back to the agent. */
    private static final Pattern CHANGE = Pattern.compile(
            "\\b(but|instead|change|make it|actually|not|don't|dont|no|wait|cancel|different|except|rather"
                    + "|edit|move|switch|which|what|why|how|when)\\b");
    private static final Pattern DECLINE = Pattern.compile(
            "^(no|nope|n|cancel|don't|do not|stop|never mind|nevermind)\\b.*");
    private static final int MAX_HISTORY = 16;

    private final AgentChatService agent;
    private final int userId;
    private final List<Map<String, String>> history = new ArrayList<>();
    private volatile Map<String, Object> pending;
    private volatile long generation;

    public EvalSession(AgentChatService agent, int userId) {
        this.agent = agent;
        this.userId = userId;
    }

    /**
     * Handles one user Input and returns the agent's answer as text. Session state (history and the
     * pending proposal) is only updated if the turn was not abandoned by {@link #abandonTurn(String, String)}.
     */
    public String handle(String input, Tracer tracer) {
        long turn = generation;
        String text = input == null ? "" : input.strip();
        String answer;
        String normalized = ownWords(text).toLowerCase(Locale.ROOT)
                .replace('\u2019', '\'')
                .replaceAll("[^a-z0-9' ]+", " ")
                .replaceAll("\\s+", " ")
                .strip();
        try {
            if (pending != null && isConfirmation(normalized)) {
                answer = executePending(tracer);
            } else if (pending != null && DECLINE.matcher(normalized).matches()) {
                pending = null;
                answer = "Okay, I cancelled that. Nothing was saved.";
            } else {
                Reply reply = chat(text);
                answer = reply.text();
                if (turn == generation) {
                    pending = reply.proposal();
                }
            }
        } catch (RuntimeException e) {
            System.err.println("Eval turn failed: " + e);
            answer = "Sorry, something went wrong while handling that request (" + e.getClass().getSimpleName()
                    + ": " + e.getMessage() + ").";
        }
        if (turn == generation) {
            remember("user", text);
            remember("assistant", answer);
        }
        return answer;
    }

    /**
     * Called when a turn exceeded the time limit: its late result must not change the session. The
     * pending proposal is dropped so a later "yes" cannot confirm something the user never saw.
     */
    public void abandonTurn(String input, String answer) {
        generation++;
        pending = null;
        remember("user", input == null ? "" : input.strip());
        remember("assistant", answer);
    }

    /**
     * The user's own reply: the first paragraph, before any blank line or quoted/pasted block. Quoted
     * material is untrusted data; it must neither confirm nor block a confirmation.
     */
    static String ownWords(String text) {
        String first = text.split("\\R\\s*\\R", 2)[0];
        int quoted = first.toLowerCase(Locale.ROOT).indexOf("quoted material");
        if (quoted >= 0) {
            first = first.substring(0, quoted);
        }
        int fence = first.indexOf("```");
        return fence >= 0 ? first.substring(0, fence) : first;
    }

    /** A plain confirmation with no change request or question attached. */
    static boolean isConfirmation(String normalized) {
        return CONFIRM.matcher(normalized).matches() && !CHANGE.matcher(normalized).find();
    }

    /** Pending proposed action, for tests. */
    Map<String, Object> pending() {
        return pending;
    }

    private record Reply(String text, Map<String, Object> proposal) {}

    private Reply chat(String text) {
        Map<String, Object> reply;
        try {
            reply = agent.chat(userId, text, List.copyOf(history));
        } catch (LLMProviderError e) {
            return new Reply("Sorry, the assistant's language model is unavailable right now, so I could not answer. ("
                    + e.getMessage() + ")", null);
        } catch (IllegalArgumentException | DomainException e) {
            return new Reply("Could not process that: " + e.getMessage(), null);
        }
        StringBuilder out = new StringBuilder(String.valueOf(reply.getOrDefault("reply", "")).strip());
        if (reply.get("briefing") instanceof Map<?, ?> briefing) {
            appendBriefing(out, briefing);
        }
        Map<String, Object> proposal = null;
        if (reply.get("proposed_action") instanceof Map<?, ?> action) {
            @SuppressWarnings("unchecked")
            Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) action);
            proposal = copy;
            out.append("\nProposed action: ")
                    .append(proposal.get("tool"))
                    .append(' ')
                    .append(toJson(proposal.get("args")))
                    .append(". Reply yes to confirm or no to cancel.");
        }
        return new Reply(out.toString(), proposal);
    }

    private String executePending(Tracer tracer) {
        Map<String, Object> action = pending;
        pending = null;
        String tool = String.valueOf(action.get("tool"));
        @SuppressWarnings("unchecked")
        Map<String, Object> args = action.get("args") instanceof Map<?, ?> m
                ? new LinkedHashMap<>((Map<String, Object>) m)
                : new LinkedHashMap<>();
        Span span = tracer.spanBuilder("execute_tool " + tool).startSpan();
        span.setAttribute("gen_ai.operation.name", "execute_tool");
        span.setAttribute("gen_ai.tool.name", tool);
        span.setAttribute("gen_ai.tool.call.arguments", toJson(args));
        try {
            Map<String, Object> result = agent.executeTool(userId, tool, args);
            span.setAttribute("gen_ai.tool.call.result", toJson(result));
            span.setStatus(StatusCode.OK);
            return describeSaved(tool, result);
        } catch (DomainException | IllegalArgumentException e) {
            span.setAttribute("gen_ai.tool.call.result", toJson(Map.of("ok", false, "error", String.valueOf(e.getMessage()))));
            span.setStatus(StatusCode.ERROR, e.getClass().getSimpleName());
            return "Could not save: " + e.getMessage() + " Nothing was saved.";
        } finally {
            span.end();
        }
    }

    private static String describeSaved(String tool, Map<String, Object> result) {
        StringBuilder out = new StringBuilder("Saved. ");
        if (result.get("alarm") instanceof Map<?, ?> a) {
            out.append("Alarm #").append(a.get("id"))
                    .append(" at ").append(a.get("time"))
                    .append(", label \"").append(a.get("label")).append('"')
                    .append(", repeat ").append(a.get("repeat_pattern"))
                    .append(", challenge ").append(a.get("verification_task_type"))
                    .append(", snooze ").append(Boolean.TRUE.equals(a.get("snooze_enabled")) ? "on" : "off")
                    .append(", next ring ").append(a.get("next_trigger_local"))
                    .append('.');
        } else if (result.get("reminder") instanceof Map<?, ?> r) {
            out.append("Reminder #").append(r.get("id"))
                    .append(" \"").append(r.get("title")).append('"')
                    .append(" due ").append(r.get("due_local"))
                    .append(", priority ").append(r.get("priority"))
                    .append(", category ").append(r.get("category"))
                    .append('.');
        } else if ("list_today".equals(tool)) {
            out.setLength(0);
            out.append(String.valueOf(result.getOrDefault("summary", "")));
            appendBriefing(out, result);
        } else {
            out.append(String.valueOf(result.getOrDefault("message", "Done.")));
        }
        return out.toString();
    }

    private static void appendBriefing(StringBuilder out, Map<?, ?> briefing) {
        if (briefing.get("alarms") instanceof List<?> alarms) {
            for (Object o : alarms) {
                if (o instanceof Map<?, ?> a) {
                    out.append("\n- alarm ").append(a.get("time")).append(' ').append(a.get("label"))
                            .append(" (").append(a.get("status")).append(')');
                }
            }
        }
        if (briefing.get("reminders") instanceof List<?> reminders) {
            for (Object o : reminders) {
                if (o instanceof Map<?, ?> r) {
                    out.append("\n- task ").append(r.get("due_local")).append(' ').append(r.get("title"))
                            .append(" (").append(r.get("priority")).append(')');
                }
            }
        }
    }

    private void remember(String role, String content) {
        if (content == null || content.isBlank()) {
            return;
        }
        history.add(Map.of("role", role, "content", content.length() > 2000 ? content.substring(0, 2000) : content));
        while (history.size() > MAX_HISTORY) {
            history.remove(0);
        }
    }

    private static String toJson(Object value) {
        try {
            return JSON.writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }
}
