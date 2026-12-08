package com.riseup.ai;

import java.util.List;
import java.util.Map;

/**
 * Optional listener for completed model calls. The app registers none; the KUMA evaluation session
 * uses it to record each real model request and reply as trace evidence.
 */
@FunctionalInterface
public interface LlmCallObserver {
    LlmCallObserver NONE = (task, provider, model, system, messages, output, error, startEpochNanos, endEpochNanos) -> { };

    /**
     * Called once per attempt, after the provider returns or fails.
     *
     * @param task      route name (chat, parse, prioritize, ...)
     * @param provider  provider name (openai, claude, mock)
     * @param model     model id
     * @param system    system prompt sent, may be null
     * @param messages  conversation messages sent (role + content)
     * @param output    reply text, null when the call failed
     * @param error     failure, null when the call succeeded
     */
    void onCall(
            String task,
            String provider,
            String model,
            String system,
            List<Map<String, String>> messages,
            String output,
            Throwable error,
            long startEpochNanos,
            long endEpochNanos);
}
