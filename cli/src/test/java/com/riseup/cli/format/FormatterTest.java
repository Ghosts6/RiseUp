package com.riseup.cli.format;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.riseup.cli.command.Result;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class FormatterTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final TableFormatter table = new TableFormatter();

    private JsonNode json(String s) throws Exception { return mapper.readTree(s); }

    @Test void arrayOfObjectsBecomesTableUsingFirstRowColumns() throws Exception {
        String out = table.format(Result.ok(json("[{\"id\":1,\"label\":\"A\"},{\"id\":2,\"label\":null}]")));
        assertThat(out).isEqualTo("id | label\n------------------------\n1 | A\n2 | -");
    }

    @Test void missingColumnAndNestedCellsInRows() throws Exception {
        String out = table.format(Result.ok(json("[{\"id\":1,\"cfg\":{\"n\":2}},{\"id\":2}]")));
        assertThat(out).contains("1 | {\"n\":2}").contains("2 | -");
    }

    @Test void emptyArrayAndScalarArray() throws Exception {
        assertThat(table.format(Result.ok(json("[]")))).isEqualTo("(empty)");
        assertThat(table.format(Result.ok(json("[1,2]")))).isEqualTo("[1,2]".replace("[1,2]", json("[1,2]").asText()));
    }

    @Test void objectRendersNestedBlocksArraysAndNone() throws Exception {
        String out = table.format(Result.ok(json("""
            {"status":"ok","llm":{"chat":"openai:gpt","vision":"claude"},"tags":["a","b"],
             "empty":{},"none":[],"missing":null,"items":[{"k":1},{"k":2}]}""")));
        assertThat(out).isEqualTo(String.join("\n",
                "  status : ok",
                "  llm :",
                "    chat : openai:gpt",
                "    vision : claude",
                "  tags : a, b",
                "  empty : (none)",
                "  none : (none)",
                "  missing : -",
                "  items :",
                "    -",
                "      k : 1",
                "    -",
                "      k : 2"));
    }

    @Test void messageIsAppendedAndBlankIgnored() throws Exception {
        assertThat(table.format(Result.ok(json("{\"a\":1}"), "Saved."))).isEqualTo("  a : 1\nSaved.");
        assertThat(table.format(Result.message("Only text"))).isEqualTo("Only text");
        assertThat(table.format(Result.ok(null, "  "))).isEmpty();
    }

    @Test void nonJsonDataUsesToString() throws Exception {
        assertThat(table.format(Result.ok(Map.of("deleted", 3)))).isEqualTo("{deleted=3}");
        assertThat(table.format(Result.ok(42))).isEqualTo("42");
        assertThat(table.format(Result.ok(json("null")))).isEmpty();
        assertThat(table.format(Result.ok(json("\"text\"")))).isEqualTo("text");
    }

    @Test void jsonFormatterPrettyPrintsDataOrWrapsMessage() throws Exception {
        JsonFormatter f = new JsonFormatter();
        assertThat(f.format(Result.ok(json("{\"a\":1}")))).isEqualTo("{\n  \"a\" : 1\n}".replace("\n", System.lineSeparator()));
        assertThat(f.format(Result.message("hi"))).contains("\"message\" : \"hi\"");
    }

    @Test void jsonFormatterFallsBackToToStringForUnserialisableData() {
        Object weird = new Object() { public Object getSelf() { return this; } @Override public String toString() { return "weird"; } };
        assertThat(new JsonFormatter().format(Result.ok(weird))).isEqualTo("weird");
    }
}
