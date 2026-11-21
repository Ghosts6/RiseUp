package com.riseup.verification;

import com.riseup.error.ValidationFailedException;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.RepeatedTest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;

import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** F02 verification strategies, the factory, and challenge configuration. */
class VerificationStrategiesTest {

    static VerificationResponse answer(String a) {
        VerificationResponse r = new VerificationResponse();
        r.setAnswer(a);
        return r;
    }

    static VerificationResponse photo(String b64) {
        VerificationResponse r = new VerificationResponse();
        r.setImageBase64(b64);
        return r;
    }

    /** Detector double that records what it was asked and returns a fixed verdict. */
    static final class StubDetector implements ObjectDetector {
        byte[] seen; String target; boolean ok = true;
        @Override public DetectionResult detect(byte[] image, String t) {
            seen = image; target = t;
            return new DetectionResult(ok, ok ? "Detected " + t : "That is not a " + t, ok ? List.of(t) : List.of());
        }
    }

    // ------------------------------------------------------------------ MathTask

    @Nested class Math {
        @ParameterizedTest(name = "({0} {3} {1}) + {2} = {4}")
        @CsvSource({"2,5,1,+,8", "9,4,3,-,8", "6,7,0,*,42", "3,10,5,-,-2"})
        void answerFollowsOperator(int a, int b, int c, String op, int expected) {
            MathTask t = new MathTask(a, b, c, op);
            assertThat(t.answer()).isEqualTo(expected);
            assertThat(t.equation()).isEqualTo("(" + a + " " + op + " " + b + ") + " + c);
            assertThat(t.validate(answer(String.valueOf(expected))).isSuccess()).isTrue();
        }

        @Test void unknownOperatorIsAnError() {
            assertThatThrownBy(() -> new MathTask(1, 1, 1, "/").answer()).isInstanceOf(IllegalStateException.class);
        }

        @ParameterizedTest
        @ValueSource(strings = {"abc", "", "8.0", "  "})
        void nonIntegerAnswersAskForWholeNumber(String given) {
            assertThat(new MathTask(2, 5, 1, "+").validate(answer(given)).getMessage()).isEqualTo("Enter a whole number.");
        }

        @Test void nullAnswerIsRejectedNotCrashed() {
            assertThat(new MathTask(2, 5, 1, "+").validate(answer(null)).isSuccess()).isFalse();
        }

        @Test void whitespaceAroundAnswerIsAccepted() {
            assertThat(new MathTask(2, 5, 1, "+").validate(answer(" 8 ")).isSuccess()).isTrue();
        }

        @Test void wrongAnswerKeepsChallengeAndResets() {
            MathTask t = new MathTask(2, 5, 1, "+");
            VerificationResult r = t.validate(answer("9"));
            assertThat(r.isSuccess()).isFalse();
            assertThat(r.getMessage()).contains("try again");
            assertThat(t.resetsOnFailure()).isTrue();
        }

        @RepeatedTest(25)
        void difficultiesStayInDocumentedRanges() {
            Random rng = new Random();
            MathTask easy = MathTask.generate(rng, "easy");
            assertThat(easy.toState().get("op")).isIn("+", "-");
            assertThat(easy.answer()).isBetween(0, 45);                    // never negative for easy
            MathTask hard = MathTask.generate(rng, "HARD");
            assertThat(hard.answer()).isGreaterThan(-200);
            MathTask medium = MathTask.generate(rng);
            assertThat(medium.toState()).containsKeys("a", "b", "c", "op");
            assertThat(MathTask.generate(rng, null).getTaskType()).isEqualTo("math");
        }

        @Test void promptAndStateRoundTripThroughFactory() {
            MathTask t = new MathTask(4, 3, 2, "*");
            assertThat(t.getTaskPrompt()).containsEntry("question", "Solve: (4 * 3) + 2").containsEntry("input", "number");
            VerificationTaskFactory f = new VerificationTaskFactory(true, new StubDetector(), new Random(1));
            MathTask back = (MathTask) f.fromState(t.toState());
            assertThat(back.answer()).isEqualTo(14);
        }
    }

    // ------------------------------------------------------------------ TriviaTask

    @Nested class Trivia {
        @Test void everyBankItemHasValidCorrectIndex() {
            for (TriviaTask.TriviaItem item : TriviaTask.TRIVIA_BANK) {
                assertThat(item.correct()).isBetween(0, item.choices().size() - 1);
                assertThat(item.choices()).doesNotHaveDuplicates();
            }
        }

        @Test void backendLanguageQuestionMatchesTheJavaBackend() {
            TriviaTask.TriviaItem q = TriviaTask.TRIVIA_BANK.stream()
                    .filter(i -> i.question().contains("RiseUp's backend")).findFirst().orElseThrow();
            assertThat(q.choices().get(q.correct())).isEqualTo("Java");
        }

        @Test void acceptsIndexOrChoiceTextCaseInsensitive() {
            TriviaTask t = new TriviaTask(3); // capital of Canada → Ottawa (index 1)
            assertThat(t.validate(answer("1")).isSuccess()).isTrue();
            assertThat(t.validate(answer(" ottawa ")).isSuccess()).isTrue();
            assertThat(t.validate(answer("OTTAWA")).isSuccess()).isTrue();
        }

        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"0", "2", "Toronto", "-1", "99", "1.0"})
        void rejectsWrongOrMalformedAnswers(String given) {
            assertThat(new TriviaTask(3).validate(answer(given)).isSuccess()).isFalse();
        }

        @Test void indexWrapsAroundBank() {
            int n = TriviaTask.TRIVIA_BANK.size();
            assertThat(new TriviaTask(n + 2).getIndex()).isEqualTo(2);
            assertThat(new TriviaTask(3).getTaskPrompt()).containsEntry("input", "choice").containsKey("choices");
            assertThat(new TriviaTask(3).toState()).containsEntry("index", 3);
            assertThat(TriviaTask.generate(new Random(5)).resetsOnFailure()).isTrue();
        }
    }

    // ------------------------------------------------------------------ Custom / ObjectDetection

    @Test void customTaskNeedsCompletionFlag() {
        CustomTask t = new CustomTask("Drink a glass of water");
        assertThat(t.validate(answer("done")).isSuccess()).isFalse();
        VerificationResponse done = new VerificationResponse();
        done.setCompleted(true);
        assertThat(t.validate(done).isSuccess()).isTrue();
        assertThat(t.getTaskPrompt()).containsEntry("question", "Drink a glass of water").containsEntry("input", "confirm");
        assertThat(new CustomTask("  ").getTaskPrompt().get("question")).isEqualTo("Complete your custom task");
        assertThat(new CustomTask(null).toState()).containsEntry("type", "custom");
        assertThat(t.resetsOnFailure()).isFalse();
    }

    @Nested class ObjectDetection {
        private final StubDetector detector = new StubDetector();
        private final ObjectDetectionTask task = new ObjectDetectionTask("coffee mug", detector);

        @Test void promptAsksForPhotoOfTarget() {
            assertThat(task.getTaskPrompt()).containsEntry("input", "photo").containsEntry("target", "coffee mug");
            assertThat(task.toState()).containsEntry("target", "coffee mug");
        }

        @Test void missingPhotoOrCameraErrorIsCameraError() {
            assertThat(task.validate(photo(null)).isCameraError()).isTrue();
            assertThat(task.validate(photo(" ")).isCameraError()).isTrue();
            VerificationResponse cam = photo("abcd");
            cam.setCameraError(true);
            assertThat(task.validate(cam).isCameraError()).isTrue();
            assertThat(detector.seen).isNull();
        }

        @Test void dataUrlPrefixIsStrippedBeforeDetection() {
            byte[] img = {1, 2, 3, 4};
            VerificationResult r = task.validate(photo("data:image/jpeg;base64," + Base64.getEncoder().encodeToString(img)));
            assertThat(r.isSuccess()).isTrue();
            assertThat(detector.seen).isEqualTo(img);
            assertThat(detector.target).isEqualTo("coffee mug");
            assertThat(r.getData()).containsEntry("detected", List.of("coffee mug"));
        }

        @Test void detectorRejectionIsPassedThrough() {
            detector.ok = false;
            VerificationResult r = task.validate(photo(Base64.getEncoder().encodeToString(new byte[]{9, 9})));
            assertThat(r.isSuccess()).isFalse();
            assertThat(r.getMessage()).isEqualTo("That is not a coffee mug");
        }

        @Test void undecodableBase64IsFriendlyError() {
            VerificationResult r = task.validate(photo("%%% not base64 %%%"));
            assertThat(r.isSuccess()).isFalse();
            assertThat(r.getMessage()).isEqualTo("Photo could not be decoded");
        }

        @Test void generatedTargetComesFromList() {
            assertThat(ObjectDetectionTask.generate(new Random(3), null).toState().get("target"))
                    .isIn(ObjectDetectionTask.OBJECT_TARGETS.toArray());
        }
    }

    // ------------------------------------------------------------------ SeriesTask

    @Nested class Series {
        private final VerificationTaskFactory factory = new VerificationTaskFactory(true, new StubDetector(), new Random(7));

        private VerificationResponse correctFor(SeriesTask s) {
            @SuppressWarnings("unchecked")
            Map<String, Object> cur = (Map<String, Object>) s.toState().get("current");
            VerificationTask unit = factory.fromState(cur);
            if (unit instanceof MathTask m) return answer(String.valueOf(m.answer()));
            TriviaTask t = (TriviaTask) unit;
            return answer(String.valueOf(t.question().correct()));
        }

        @Test void threeQuestionMathSeriesAdvancesThenFinishes() {
            SeriesTask s = SeriesTask.start("math", new ChallengeConfig("easy", 3, ""), new Random(1));
            assertThat(s.getTaskPrompt().get("question").toString()).startsWith("Question 1 of 3 — Solve:");
            assertThat(s.getTaskPrompt()).containsEntry("series_index", 1).containsEntry("series_total", 3)
                    .containsEntry("difficulty", "easy");

            for (int i = 1; i <= 2; i++) {
                VerificationResult r = s.validate(correctFor(s));
                assertThat(r.isSuccess()).isTrue();
                assertThat(r.getMessage()).isEqualTo("Correct! " + (3 - i) + " more to go.");
                assertThat(r.getData()).containsEntry("continue", true);
                @SuppressWarnings("unchecked")
                Map<String, Object> next = (Map<String, Object>) r.getData().get("next_state");
                s = (SeriesTask) factory.fromState(next);
                assertThat(next).containsEntry("index", i);
            }
            VerificationResult last = s.validate(correctFor(s));
            assertThat(last.isSuccess()).isTrue();
            assertThat(last.getMessage()).isEqualTo("All 3 questions done — nice work!");
            assertThat(last.getData()).isNullOrEmpty();
        }

        @Test void wrongAnswerDoesNotAdvance() {
            SeriesTask s = SeriesTask.start("trivia", new ChallengeConfig("medium", 2, ""), new Random(2));
            VerificationResult r = s.validate(answer("definitely wrong"));
            assertThat(r.isSuccess()).isFalse();
            assertThat(s.resetsOnFailure()).isTrue();
            SeriesTask regenerated = s.regenerateCurrent();
            assertThat(regenerated.toState()).containsEntry("index", 0).containsEntry("total", 2);
            assertThat(regenerated.debugParts()).containsExactly("trivia 1/2");
        }

        @Test void questionCountIsClampedToOneToFive() {
            assertThat(SeriesTask.start("math", new ChallengeConfig("medium", 9, ""), new Random()).toState())
                    .containsEntry("total", 5);
            SeriesTask weird = new SeriesTask("math", null, 0, -3, new MathTask(1, 1, 1, "+"), null);
            assertThat(weird.toState()).containsEntry("total", 1).containsEntry("index", 0).containsEntry("difficulty", "medium");
            assertThat(weird.getTaskType()).isEqualTo("math");
        }
    }

    // ------------------------------------------------------------------ ChallengeConfig

    @Nested class Config {
        @ParameterizedTest
        @NullAndEmptySource
        @ValueSource(strings = {"   "})
        void blankMeansDefaults(String raw) {
            assertThat(ChallengeConfig.parse(raw)).isEqualTo(ChallengeConfig.defaults());
        }

        @Test void jsonIsParsedAndClamped() {
            assertThat(ChallengeConfig.parse("{\"difficulty\":\"HARD\",\"questions\":3,\"text\":\"x\"}"))
                    .isEqualTo(new ChallengeConfig("hard", 3, "x"));
            assertThat(ChallengeConfig.parse("{\"questions\":0}").questions()).isEqualTo(1);
            assertThat(ChallengeConfig.parse("{\"questions\":42}").questions()).isEqualTo(5);
            assertThat(ChallengeConfig.parse("{\"difficulty\":\"insane\"}").difficulty()).isEqualTo("medium");
        }

        @Test void legacyPlainTextAndBrokenJsonBecomeText() {
            assertThat(ChallengeConfig.parse("Make your bed")).isEqualTo(new ChallengeConfig("medium", 1, "Make your bed"));
            assertThat(ChallengeConfig.parse("{not json").text()).isEqualTo("{not json");
        }

        @Test void storageRoundTrip() {
            ChallengeConfig c = new ChallengeConfig("easy", 4, "stretch");
            assertThat(ChallengeConfig.parse(c.toStorage())).isEqualTo(c);
            assertThat(new ChallengeConfig(null, 99, "").toStorage()).isEqualTo("{\"difficulty\":\"medium\",\"questions\":5}");
            assertThat(ChallengeConfig.isDifficulty("easy")).isTrue();
            assertThat(ChallengeConfig.isDifficulty("Easy")).isFalse();
        }
    }

    // ------------------------------------------------------------------ Factory (Factory Method)

    @Nested class Factory {
        private final VerificationTaskFactory cam = new VerificationTaskFactory(true, new StubDetector(), new Random(1));
        private final VerificationTaskFactory noCam = new VerificationTaskFactory(false, new StubDetector(), null);

        @Test void createsEachStrategy() {
            assertThat(cam.create("object_detection", null, 0)).isInstanceOf(ObjectDetectionTask.class);
            assertThat(cam.create("custom", "Make bed", 0).getTaskPrompt()).containsEntry("question", "Make bed");
            assertThat(cam.create("custom", "{\"text\":\"Stretch\"}", 0).getTaskPrompt()).containsEntry("question", "Stretch");
            assertThat(cam.create("math", "{\"questions\":2}", 0)).isInstanceOf(SeriesTask.class);
            assertThat(cam.create("trivia", "{\"questions\":3}", 0)).isInstanceOf(SeriesTask.class);
        }

        @Test void cameraFailuresFallBackToMath() {
            assertThat(cam.create("object_detection", null, 1)).isInstanceOf(ObjectDetectionTask.class);
            assertThat(cam.create("object_detection", null, VerificationTaskFactory.MAX_CAMERA_FAILURES)).isInstanceOf(MathTask.class);
            assertThat(noCam.create("object_detection", null, 0)).isInstanceOf(MathTask.class);
            assertThat(noCam.create("object_detection", "{\"questions\":2}", 0)).isInstanceOf(SeriesTask.class);
        }

        @Test void everyStrategyRestoresFromItsState() {
            for (String type : List.of("math", "trivia", "custom", "object_detection")) {
                VerificationTask t = cam.create(type, "Walk", 0);
                assertThat(cam.fromState(t.toState()).toState()).isEqualTo(t.toState());
            }
            SeriesTask s = (SeriesTask) cam.create("math", "{\"questions\":3}", 0);
            assertThat(cam.fromState(s.toState()).toState()).isEqualTo(s.toState());
        }

        @Test void unknownTypesAreValidationErrors() {
            assertThatThrownBy(() -> cam.create("sudoku", null, 0)).isInstanceOf(ValidationFailedException.class)
                    .hasMessageContaining("sudoku");
            assertThatThrownBy(() -> cam.fromState(Map.of("type", "mystery"))).isInstanceOf(ValidationFailedException.class)
                    .hasMessageContaining("Corrupt");
        }
    }

    // ------------------------------------------------------------------ BasicImageDetector (local gate)

    @Nested class BasicDetector {
        private final BasicImageDetector d = new BasicImageDetector();

        private byte[] jpeg(int size, boolean noisy) {
            byte[] b = new byte[size];
            Random r = new Random(4);
            for (int i = 0; i < size; i++) b[i] = noisy ? (byte) r.nextInt(256) : (byte) 0x80;
            b[0] = (byte) 0xFF; b[1] = (byte) 0xD8; b[2] = (byte) 0xFF;
            return b;
        }

        @Test void rejectsNullTinyAndNonImages() {
            assertThat(d.detect(null, "mug").ok()).isFalse();
            assertThat(d.detect(new byte[]{1, 2}, "mug").reason()).contains("corrupt");
            assertThat(d.detect("GIF89a-------".getBytes(), "mug").reason()).contains("Unsupported");
        }

        @Test void rejectsSmallAndBlankPhotos() {
            assertThat(d.detect(jpeg(200, true), "mug").reason()).contains("too small");
            assertThat(d.detect(jpeg(20_000, false), "mug").reason()).contains("blank");
        }

        @Test void acceptsReasonableJpegAndPng() {
            assertThat(d.detect(jpeg(20_000, true), "mug").ok()).isTrue();
            byte[] png = jpeg(20_000, true);
            png[0] = (byte) 0x89; png[1] = 'P'; png[2] = 'N'; png[3] = 'G';
            assertThat(d.detect(png, "door").detected()).containsExactly("door");
        }
    }
}
