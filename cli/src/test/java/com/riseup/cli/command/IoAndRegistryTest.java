package com.riseup.cli.command;

import com.riseup.cli.ExitCodes;
import com.riseup.cli.api.ApiClient;
import com.riseup.cli.format.JsonFormatter;
import com.riseup.cli.format.TableFormatter;
import com.riseup.cli.support.CliRun;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class IoAndRegistryTest {

    /** Builds an Io whose stdin is {@code input}; returns what the lambda produced plus captured stdout. */
    private static <T> T withIo(String input, boolean yes, boolean interactive, java.util.function.Function<Io, T> f,
                                AtomicReference<String> out) {
        AtomicReference<T> result = new AtomicReference<>();
        CliRun run = CliRun.capture(input, () -> {
            result.set(f.apply(new Io(yes, interactive, new TableFormatter())));
            return 0;
        });
        if (out != null) out.set(run.out());
        return result.get();
    }

    private static boolean ask(String input, boolean yes, boolean interactive, boolean dflt, AtomicReference<String> out) {
        Boolean b = withIo(input, yes, interactive, io -> io.confirm("Proceed?", dflt), out);
        return b;
    }

    private static String read(String input, boolean interactive, java.util.function.Function<Io, String> f) {
        String v = withIo(input, false, interactive, f, null);
        return v;
    }

    @ParameterizedTest(name = "answer \"{0}\" with default {1} -> {2}")
    @CsvSource({
            "y,false,true", "yes,false,true", "Y,false,true",
            "n,true,false", "no,true,false",
            "'',true,true", "'',false,false",
            "maybe,true,true", "maybe,false,false"
    })
    void confirmInteractiveAnswers(String answer, boolean dflt, boolean expected) {
        boolean got = ask(answer + "\n", false, true, dflt, null);
        assertThat(got).isEqualTo(expected);
    }

    @Test void confirmShowsDefaultInPrompt() {
        AtomicReference<String> out = new AtomicReference<>();
        withIo("\n", false, true, io -> io.confirm("Delete?", false), out);
        assertThat(out.get()).contains("Delete? [y/N]");
        withIo("\n", false, true, io -> io.confirm("Save?", true), out);
        assertThat(out.get()).contains("Save? [Y/n]");
    }

    @Test void confirmAtEndOfInputUsesDefault() {
        assertThat(ask("", false, true, true, null)).isTrue();
        assertThat(ask("", false, true, false, null)).isFalse();
    }

    @Test void assumeYesSkipsThePrompt() {
        AtomicReference<String> out = new AtomicReference<>();
        assertThat(ask("n\n", true, true, false, out)).isTrue();
        assertThat(out.get()).doesNotContain("Proceed?");
    }

    @Test void nonInteractiveConfirmReturnsDefaultWithoutReading() {
        assertThat(ask("y\n", false, false, false, null)).isFalse();
    }

    @Test void promptReadsTrimmedLine() {
        assertThat(read("  9am  \n", true, io -> io.prompt("What time?"))).isEqualTo("9am");
    }

    @Test void promptFailsWhenNonInteractiveOrInputEnds() {
        assertThatThrownBy(() -> withIo("9am\n", false, false, io -> io.prompt("What time?"), null))
                .isInstanceOf(UserInputError.class).hasMessageContaining("What time?");
        assertThatThrownBy(() -> withIo("", false, true, io -> io.prompt("What time?"), null))
                .isInstanceOf(UserInputError.class).hasMessageContaining("re-run with more detail");
    }

    @Test void readOptionalReturnsNullAtEnd() {
        assertThat(read("", true, io -> io.readOptional("you"))).isNull();
        assertThat(read("hi\n", true, io -> io.readOptional("you"))).isEqualTo("hi");
    }

    @Test void stdinIsNotATerminalUnderTest() {
        assertThat(Io.stdinIsTerminal()).isFalse();
    }

    @Test void printSkipsBlankOutputAndPrintRawFormats() {
        ByteArrayOutputStream out = new ByteArrayOutputStream(), err = new ByteArrayOutputStream();
        Io io = new Io(false, false, new TableFormatter(),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
        io.print(Result.message(""));
        assertThat(out.toString(StandardCharsets.UTF_8)).isEmpty();
        io.printRaw("plain");
        io.error("bad");
        assertThat(out.toString(StandardCharsets.UTF_8)).isEqualTo("plain" + System.lineSeparator());
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("bad");
        assertThat(io.isJson()).isFalse();
        assertThat(new Io(false, false, new JsonFormatter()).isJson()).isTrue();
    }

    // ------------------------------------------------------------------ registry

    @Test void registryKnowsEveryVerb() {
        CommandRegistry r = new CommandRegistry();
        assertThat(r.names()).contains("alarm.add", "alarm.verify", "task.add", "remind", "agent.chat", "agent.today",
                "escalation.explain", "recommend.apply", "history", "health").hasSize(40);
    }

    @Test void duplicateRegistrationIsRejected() {
        CommandRegistry r = new CommandRegistry();
        assertThatThrownBy(() -> r.register("health", (a, y) -> (api, io) -> 0))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("already registered");
    }

    @Test void unknownCommandIsUserError() {
        assertThatThrownBy(() -> new CommandRegistry().bind("nope", null, false))
                .isInstanceOf(UserInputError.class).hasMessageContaining("Unknown command: nope");
    }

    @Test void runBoundMapsExceptionsToExitCodes() {
        ByteArrayOutputStream err = new ByteArrayOutputStream();
        Io io = new Io(false, false, new TableFormatter(), new PrintStream(new ByteArrayOutputStream()),
                new PrintStream(err, true, StandardCharsets.UTF_8));
        ApiClient api = new ApiClient("http://unused", null);
        assertThat(CommandRegistry.runBound((a, i) -> 0, api, io)).isEqualTo(ExitCodes.SUCCESS);
        assertThat(CommandRegistry.runBound((a, i) -> { throw new UserInputError("bad flag"); }, api, io))
                .isEqualTo(ExitCodes.USAGE);
        assertThat(CommandRegistry.runBound((a, i) -> { throw new IllegalStateException("crash"); }, api, io))
                .isEqualTo(ExitCodes.ERROR);
        assertThat(err.toString(StandardCharsets.UTF_8)).contains("Error: bad flag").contains("Error: crash");
    }

    @Test void resultFactories() {
        assertThat(Result.ok("d").exitCode()).isEqualTo(ExitCodes.SUCCESS);
        assertThat(Result.ok("d", "m").message()).isEqualTo("m");
        assertThat(Result.message("m").data()).isNull();
        assertThat(Result.error("d", "m").exitCode()).isEqualTo(ExitCodes.ERROR);
    }
}
