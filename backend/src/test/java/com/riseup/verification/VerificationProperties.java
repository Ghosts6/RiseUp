package com.riseup.verification;

import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;

import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;

/** F02 challenges: invariants over generated tasks and generated configurations. */
class VerificationProperties {

    private static VerificationResponse answer(String a) {
        VerificationResponse r = new VerificationResponse();
        r.setAnswer(a);
        return r;
    }

    @Property
    void generatedMathAcceptsOnlyItsAnswer(@ForAll long seed, @ForAll("difficulties") String difficulty,
                                          @ForAll @IntRange(min = 1, max = 1000) int offset) {
        MathTask t = MathTask.generate(new Random(seed), difficulty);
        assertThat(t.validate(answer(String.valueOf(t.answer()))).isSuccess()).isTrue();
        assertThat(t.validate(answer(String.valueOf(t.answer() + offset))).isSuccess()).isFalse();
        assertThat(t.validate(answer(String.valueOf(t.answer() - offset))).isSuccess()).isFalse();
        if ("easy".equals(difficulty)) assertThat(t.answer()).isNotNegative();
    }

    @Provide Arbitrary<String> difficulties() { return Arbitraries.of("easy", "medium", "hard"); }

    @Property
    void triviaAcceptsTheCorrectChoiceByIndexOrTextAndNothingElse(@ForAll @IntRange(min = 0, max = 10_000) int index,
                                                                @ForAll @IntRange(min = 0, max = 3) int pick) {
        TriviaTask t = new TriviaTask(index);
        TriviaTask.TriviaItem q = t.question();
        boolean right = pick == q.correct();
        assertThat(t.validate(answer(String.valueOf(pick))).isSuccess()).isEqualTo(right);
        assertThat(t.validate(answer(q.choices().get(pick).toUpperCase())).isSuccess()).isEqualTo(right);
    }

    @Provide Arbitrary<ChallengeConfig> configs() {
        return Combinators.combine(Arbitraries.of("easy", "medium", "hard"), Arbitraries.integers().between(1, 5),
                Arbitraries.strings().ofMaxLength(40)).as(ChallengeConfig::new);
    }

    @Property
    void challengeConfigSurvivesStorage(@ForAll("configs") ChallengeConfig c) {
        ChallengeConfig back = ChallengeConfig.parse(c.toStorage());
        assertThat(back.difficulty()).isEqualTo(c.difficulty());
        assertThat(back.questions()).isEqualTo(c.questions());
        assertThat(back.text()).isEqualTo(c.text().isBlank() ? "" : c.text());
    }

    @Property
    void anyStoredTextParsesToASafeConfig(@ForAll String raw) {
        ChallengeConfig c = ChallengeConfig.parse(raw);                       // must never throw
        assertThat(c.questions()).isBetween(1, 5);
        assertThat(ChallengeConfig.isDifficulty(c.difficulty())).isTrue();
    }

    @Property
    void seriesNeedsExactlyTotalCorrectAnswers(@ForAll @IntRange(min = 1, max = 5) int total, @ForAll long seed) {
        VerificationTaskFactory f = new VerificationTaskFactory(false, null, new Random(seed));
        VerificationTask task = f.create("math", new ChallengeConfig("medium", total, "").toStorage(), 0);
        int answered = 0;
        while (true) {
            @SuppressWarnings("unchecked")
            var unit = task instanceof SeriesTask s
                    ? f.fromState((java.util.Map<String, Object>) s.toState().get("current")) : task;
            VerificationResult r = task.validate(answer(String.valueOf(((MathTask) unit).answer())));
            answered++;
            assertThat(r.isSuccess()).isTrue();
            if (r.getData() == null || !Boolean.TRUE.equals(r.getData().get("continue"))) break;
            @SuppressWarnings("unchecked")
            var next = (java.util.Map<String, Object>) r.getData().get("next_state");
            task = f.fromState(next);
        }
        assertThat(answered).isEqualTo(total);
    }
}
