package com.riseup.ai;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Fuzzing the LLM-output validator with a weak oracle: whatever text the model returns, the parser either yields
 * a valid result or raises ParseError (which triggers the rule fallback) — never any other exception.
 */
class ResponseParserProperties {
    private final ResponseParser parser = new ResponseParser();
    private static final List<String> METHODS = List.of("call", "sms", "alexa", "push");

    /** Mix of prose, JSON-ish fragments and real JSON — the kinds of text an LLM produces. */
    @Provide Arbitrary<String> llmText() {
        Arbitrary<String> json = Arbitraries.of("{\"method\":\"sms\"}", "{\"method\":\"fax\",\"confidence\":2}",
                "{\"order\":[1,2]}", "{\"items\":[{\"title\":\"x\"}]}", "{\"title\":\"Gym\",\"due\":\"2026-11-09T07:00\"}",
                "{\"status\":\"ok\",\"draft\":null}", "{\"method\": }", "[1,2,3]", "}{", "{}", "null");
        return Arbitraries.oneOf(Arbitraries.strings().ofMaxLength(80),
                Arbitraries.strings().ofMaxLength(20).flatMap(pre -> json.map(j -> pre + j)), json);
    }

    @Property(tries = 2000)
    void everyParserFailsOnlyWithParseError(@ForAll("llmText") String text) {
        for (Runnable call : List.<Runnable>of(
                () -> assertThat(parser.parseDecision(text, METHODS).method()).isIn(METHODS),
                () -> parser.parseReminder(text),
                () -> parser.parsePrioritize(text, List.of(1, 2)),
                () -> parser.parseRecommendations(text))) {
            try {
                call.run();
            } catch (ResponseParser.ParseError expected) {
                // routed to the rule-based fallback
            }
        }
    }

    @Property
    void anyPermutationOfIdsIsAccepted(@ForAll @IntRange(min = 1, max = 12) int n, @ForAll long seed) {
        List<Integer> ids = new ArrayList<>();
        for (int i = 1; i <= n; i++) ids.add(i * 7);
        List<Integer> order = new ArrayList<>(ids);
        Collections.shuffle(order, new Random(seed));
        assertThat(parser.parsePrioritize("{\"order\":" + order + "}", ids).get("order")).isEqualTo(order);
    }

    @Property
    void droppingOrDuplicatingAnIdIsRejected(@ForAll @IntRange(min = 2, max = 12) int n, @ForAll long seed) {
        List<Integer> ids = new ArrayList<>();
        for (int i = 1; i <= n; i++) ids.add(i);
        List<Integer> bad = new ArrayList<>(ids);
        Random r = new Random(seed);
        bad.set(r.nextInt(n), bad.get(r.nextInt(n)));          // duplicate one id, losing another (or a no-op)
        if (bad.equals(ids)) bad.remove(0);                       // make sure it really is broken
        assertThatThrownBy(() -> parser.parsePrioritize("{\"order\":" + bad + "}", ids))
                .isInstanceOf(ResponseParser.ParseError.class);
    }

    @Property
    void decisionMethodIsAlwaysOneOfTheAvailableMethods(@ForAll("anyMethod") String method) {
        try {
            assertThat(parser.parseDecision("{\"method\":\"" + method + "\",\"fallback\":\"" + method + "\"}", METHODS).method())
                    .isIn(METHODS);
        } catch (ResponseParser.ParseError e) {
            assertThat(METHODS).doesNotContain(method);
        }
    }

    @Provide Arbitrary<String> anyMethod() {
        return Arbitraries.oneOf(Arbitraries.of("call", "sms", "alexa", "push", "emergency_contact", "SMS", " sms"),
                Arbitraries.strings().alpha().ofMaxLength(10));
    }
}
