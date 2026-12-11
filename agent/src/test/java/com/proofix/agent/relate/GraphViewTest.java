package com.proofix.agent.relate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/** The offline graph view's data is what Relate answers to its query files, and nothing else. */
class GraphViewTest {

    static final ObjectMapper JSON = new ObjectMapper();
    static final Path VIEW = RelateDocsTest.REPO.resolve("examples/relate/view");

    static List<Path> queries() throws Exception {
        try (var l = Files.list(VIEW.resolve("queries"))) {
            return l.filter(p -> p.toString().endsWith(".cypher")).sorted().toList();
        }
    }

    static String name(Path query) {
        return query.getFileName().toString().replace(".cypher", "");
    }

    static String text(Path file) throws Exception {
        return Files.readString(file).replace("\r\n", "\n");
    }

    static JsonNode data() throws Exception {
        return JSON.readTree(VIEW.resolve("data.json").toFile());
    }

    @Test
    void dataJsonHoldsOnlyTheQueryFilesAndTheirRows() throws Exception {
        JsonNode data = data();
        List<String> names = new ArrayList<>();
        data.fieldNames().forEachRemaining(names::add);
        assertEquals(queries().stream().map(GraphViewTest::name).toList(), names);
        for (Path q : queries()) {
            JsonNode entry = data.get(name(q));
            assertEquals(2, entry.size(), "only cypher and rows in " + name(q));
            assertEquals(text(q).stripTrailing(), entry.get("cypher").asText());
            assertTrue(entry.get("rows").size() > 0, name(q) + " has rows");
        }
    }

    @Test
    void dataJsIsTheSameJsonForAPageOpenedFromDisk() throws Exception {
        assertEquals("window.GRAPH_VIEW_DATA =\n" + text(VIEW.resolve("data.json")).stripTrailing() + ";\n",
                text(VIEW.resolve("data.js")));
    }

    /** Asks Relate again, on a copy of the committed store. Skipped only when relate is not installed. */
    @Test
    void theRowsAreWhatRelateAnswers(@TempDir Path tmp) throws Exception {
        Path relate = RelateCli.find(null, System::getenv);
        assumeTrue(relate != null, "relate is not installed");
        Path store = Files.copy(RelateDocsTest.REPO.resolve("examples/relate/quickcart.rl"), tmp.resolve("quickcart.rl"));
        JsonNode data = data();
        for (Path q : queries()) {
            Path out = tmp.resolve("out.json");
            Process p = new ProcessBuilder(relate.toString(), "query", "--json", "--read-only", "--max-rows", "0", "-d", store.toString())
                    .redirectInput(q.toFile()).redirectOutput(out.toFile())
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            assertTrue(p.waitFor(2, TimeUnit.MINUTES), "relate finished");
            assertEquals(0, p.exitValue(), name(q));
            assertEquals(JSON.readTree(out.toFile()).get("data"), data.get(name(q)).get("rows"), name(q));
        }
        // Relate cuts an answer at 100 rows unless told not to: every run in the store must be here.
        assertEquals(105, data.get("2-runs").get("rows").size());
    }
}
