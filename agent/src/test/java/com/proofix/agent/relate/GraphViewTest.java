package com.proofix.agent.relate;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.regex.MatchResult;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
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

    @Test
    void thePageNeedsNoNetwork() throws Exception {
        String page = text(VIEW.resolve("index.html"));
        for (String file : List.of("index.html", "data.js", "data.json")) {
            String lower = text(VIEW.resolve(file)).toLowerCase(Locale.ROOT);
            for (String network : List.of("http:", "https:", "ws:", "wss:", "src=\"//", "href=", "url(", "@import",
                    "fetch(", "xmlhttprequest", "websocket", "eventsource", "sendbeacon", "import(", "localhost")) {
                assertFalse(lower.contains(network), file + " contains " + network);
            }
        }
        assertEquals(List.of("src=\"data.js\""), Pattern.compile("\\bsrc=\"[^\"]*\"").matcher(page).results().map(MatchResult::group).toList());
    }

    /** Relate in the browser: every file it names is in this repository, by a relative path. */
    @Test
    void liveRelateLoadsOnlyFilesOfThisRepository() throws Exception {
        for (String file : List.of("worker.js", "engine.js", "vendor/relate-wasm/relate.js", "vendor/relate-wasm/envelope.js", "vendor/relate-wasm/trap.js")) {
            String js = text(VIEW.resolve(file));
            assertFalse(Pattern.compile("(https?|wss?)://", Pattern.CASE_INSENSITIVE).matcher(js).find(), file + " names no host");
            List<String> imports = Pattern.compile("from '([^']+)'").matcher(js).results().map(m -> m.group(1)).toList();
            for (String i : imports) {
                assertTrue(i.startsWith("./"), file + " imports " + i);
                assertTrue(Files.isRegularFile(VIEW.resolve(file).resolveSibling(i).normalize()), file + " imports " + i);
            }
        }
        for (String f : List.of("vendor/relate-wasm/relate_bg.wasm", "vendor/relate-wasm/LICENSE", "vendor/relate-wasm/NOTICE", "../quickcart.cypher")) {
            assertTrue(Files.isRegularFile(VIEW.resolve(f).normalize()), f);
        }
        assertTrue(text(VIEW.resolve("index.html")).contains(">Live Relate runs on the hosted page<"));
    }

    @Test
    void thePagesGoalIsTheConfigsAndItSaysWhatTheDotsAre() throws Exception {
        String page = text(VIEW.resolve("index.html"));
        Matcher goal = Pattern.compile("targetP95Ms: (\\d+)").matcher(RelateDocsTest.read("examples/relate/quickcart.devbuddy.yml"));
        assertTrue(goal.find());
        assertTrue(page.contains("const GOAL_MS = " + goal.group(1) + ";"));
        assertTrue(page.contains("Data: Relate store quickcart.rl, queried with Cypher"));
        // No run in the store has a request rate, so the page must not claim the dots show one.
        assertTrue(page.contains("Dots are an animation, not real requests"));
        assertTrue(page.contains("Requests per second is not stored"));
    }
}
