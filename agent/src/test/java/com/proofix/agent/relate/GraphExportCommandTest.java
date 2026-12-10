package com.proofix.agent.relate;

import com.proofix.agent.TestMap;
import com.proofix.agent.setup.ConfigChat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

class GraphExportCommandTest {

    @TempDir
    Path tmp;

    final ByteArrayOutputStream out = new ByteArrayOutputStream();
    final ByteArrayOutputStream err = new ByteArrayOutputStream();

    /** A relate stand-in: "builds" the store as a copy of the script and counts its CREATE lines. */
    static class FakeRelate implements RelateCli {
        final List<List<String>> calls = new ArrayList<>();

        @Override
        public void load(Path script, Path store) throws IOException {
            calls.add(List.of("load", script.getFileName().toString(), store.getFileName().toString()));
            Files.copy(script, store);
        }

        @Override
        public long[] count(Path store) throws IOException {
            long nodes = 0;
            long rels = 0;
            for (String l : Files.readAllLines(store)) {
                if (l.startsWith("CREATE (:")) nodes++;
                if (l.startsWith("MATCH ")) rels++;
            }
            return new long[] {nodes, rels};
        }
    }

    Path project() throws Exception {
        Path dir = tmp.resolve("project");
        FixtureApp.create(dir.resolve("app"));
        Files.writeString(dir.resolve("devbuddy.yml"), "target: {mode: local, appDir: app, port: 8080}\nstart: {command: run}\nready: {healthUrl: /health}\n");
        return dir;
    }

    int run(Path cwd, RelateCli relate, String... args) {
        return GraphExportCommand.run(args, new GraphExportCommand.Env(cwd, tmp.resolve("data"), given -> relate),
                new PrintStream(out, true, StandardCharsets.UTF_8), new PrintStream(err, true, StandardCharsets.UTF_8));
    }

    String out() {
        return out.toString(StandardCharsets.UTF_8);
    }

    String err() {
        return err.toString(StandardCharsets.UTF_8);
    }

    @Test
    void writesTheCypherBuildsTheStoreAndSaysWhichLayersWereAdded() throws Exception {
        Path dir = project();
        Path map = TestMap.writeWithRun(tmp.resolve("given.rl"));
        FakeRelate relate = new FakeRelate();
        assertEquals(0, run(dir, relate, "graph", "export", "--config", "devbuddy.yml", "--out", "shop.rl", "--graph", map.toString()), err());

        assertTrue(out().contains("Map: " + map + " (from --graph)"), out());
        assertTrue(out().contains("L1 code: added - 2 endpoints"), out());
        assertTrue(out().contains("L2 runtime: added - 1 runs from the map, 0 rate-test levels"), out());
        assertTrue(out().contains("L3 findings: added"), out());
        assertTrue(out().contains("L4 proof: skipped - no prove_fix result with a verdict in the chats of this map"), out());
        assertTrue(Files.isRegularFile(dir.resolve("shop.cypher")));
        assertTrue(Files.isRegularFile(dir.resolve("shop.rl")));
        assertFalse(Files.exists(dir.resolve("shop.building.rl")), "the temporary store is gone");
        assertEquals(List.of(List.of("load", "shop.cypher", "shop.building.rl")), relate.calls);

        String cypher = Files.readString(dir.resolve("shop.cypher"));
        assertTrue(cypher.startsWith("// DevBuddy knowledge graph for Relate"), cypher);
        assertTrue(cypher.contains("// L1 code: added"));
        for (String leak : List.of(tmp.toString(), "src/main", "evidence", "sha256", "localhost", "://")) {
            assertFalse(cypher.contains(leak), "the export must not hold " + leak);
        }
    }

    @Test
    void withoutGraphTheMapOfThisConfigIsFound() throws Exception {
        Path dir = project();
        Path auto = ConfigChat.mapFor(tmp.resolve("data"), dir.resolve("app").normalize());
        Files.createDirectories(auto.getParent());
        TestMap.writeWithRun(auto);
        assertEquals(0, run(dir, new FakeRelate(), "graph", "export", "--config", "devbuddy.yml", "--out", "out/x.rl"), err());
        assertTrue(out().contains("Map: " + auto + " (found for this config)"), out());
        assertTrue(Files.isRegularFile(dir.resolve("out/x.cypher")));
    }

    @Test
    void noMapYetStillExportsTheCode() throws Exception {
        Path dir = project();
        assertEquals(0, run(dir, new FakeRelate(), "graph", "export", "--config", "devbuddy.yml", "--out", "x.rl"), err());
        assertTrue(out().contains("(not there yet: run `devbuddy chat --config` and a load test first, or give --graph)"), out());
        assertTrue(out().contains("L1 code: added"), out());
        assertTrue(out().contains("L2 runtime: added - 0 runs from the map"), "the code's repository tables are there: " + out());
        assertTrue(out().contains("L3 findings: skipped - no traced run on the map"), out());
        assertTrue(out().contains("L4 proof: skipped - no map"), out());
    }

    @Test
    void aRefusedValueStopsTheExportAndIsNotPrinted() throws Exception {
        Path dir = project();
        Path map = TestMap.writeWithRun(tmp.resolve("given.rl"));
        Path chats = tmp.resolve("data").resolve("chats");
        ProofLayerTest.chat(chats, "20261129-163643-9b41", "given.rl", """
                {"type": "tool_result", "tool": "prove_fix", "result": {"ran": true, "ref": "C:\\\\Users\\\\someone\\\\fix",
                 "what": "branch x", "result": "PROVEN", "summary": "Proof (DevBuddy) - x: PROVEN"}}""");
        FakeRelate relate = new FakeRelate();
        assertEquals(1, run(dir, relate, "graph", "export", "--config", "devbuddy.yml", "--out", "x.rl", "--graph", map.toString()));
        assertTrue(err().contains("refused to export: Fix node #1, property id looks like a Windows drive path "
                + "(value hidden, 20 characters). Nothing was written."), err());
        assertFalse(err().contains("someone"), "the value is not printed");
        assertFalse(Files.exists(dir.resolve("x.cypher")));
        assertTrue(relate.calls.isEmpty());
    }

    @Test
    void usageAndMissingTool() throws Exception {
        Path dir = project();
        assertEquals(2, run(dir, new FakeRelate(), "graph", "export", "--out", "x.rl"));
        assertTrue(err().contains("--config is required"));
        assertEquals(2, run(dir, new FakeRelate(), "graph", "export", "--config", "devbuddy.yml", "--out", "x.db"));
        assertTrue(err().contains("--out must name a file ending in .rl"));
        assertEquals(2, run(dir, new FakeRelate(), "graph", "export", "--config", "devbuddy.yml", "--out", "x.rl", "--bogus", "1"));
        assertEquals(1, run(dir, null, "graph", "export", "--config", "devbuddy.yml", "--out", "x.rl"));
        assertTrue(err().contains("the relate tool was not found"), err());
    }

    @Test
    void aStoreWithTheWrongCountsIsNotKept() throws Exception {
        Path dir = project();
        RelateCli shortStore = new FakeRelate() {
            @Override
            public long[] count(Path store) {
                return new long[] {1, 0};
            }
        };
        assertEquals(1, run(dir, shortStore, "graph", "export", "--config", "devbuddy.yml", "--out", "x.rl"));
        assertTrue(err().contains("the new store has 1 nodes and 0 relationships, expected"), err());
        assertFalse(Files.exists(dir.resolve("x.rl")));
        assertFalse(Files.exists(dir.resolve("x.building.rl")));
    }

    /** With the real relate tool (when installed): quotes and backslashes survive the round trip. */
    @Test
    void theRealRelateToolReadsTheEscapedStringsBack() throws Exception {
        Path exe = RelateCli.find(null, System::getenv);
        assumeTrue(exe != null, "relate is not installed");
        Path dir = project();
        Path map = TestMap.writeWithRun(tmp.resolve("given.rl"));
        String ref = "fix/it's-a \\\"test\\\\";
        ProofLayerTest.chat(tmp.resolve("data").resolve("chats"), "20261129-163643-9b41", "given.rl",
                "{\"type\": \"tool_result\", \"tool\": \"prove_fix\", \"result\": {\"ran\": true, \"ref\": \"" + ref
                        + "\", \"what\": \"branch x\", \"result\": \"PROVEN\", \"summary\": \"Proof (DevBuddy) - x: PROVEN\"}}");
        assertEquals(0, run(dir, RelateCli.real(exe), "graph", "export", "--config", "devbuddy.yml", "--out", "real.rl",
                "--graph", map.toString()), err());
        assertTrue(out().contains("Built real.rl with relate"), out());

        Process p = new ProcessBuilder(List.of(exe.toString(), "--json", "-d", dir.resolve("real.rl").toString(),
                "MATCH (f:Fix) RETURN f.branch AS b")).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        String json = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        assertEquals(0, p.waitFor());
        Map<?, ?> rows = new com.fasterxml.jackson.databind.ObjectMapper().readValue(json, Map.class);
        Object branch = ((Map<?, ?>) ((List<?>) rows.get("data")).get(0)).get("b");
        assertNotNull(branch);
        assertEquals("fix/it's-a \"test\\", branch, "the value relate reads back is the value DevBuddy had");
    }
}
