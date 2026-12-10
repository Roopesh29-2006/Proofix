package com.proofix.agent.relate;

import com.proofix.agent.TestMap;
import com.proofix.runner.graph.store.RunStore;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProofLayerTest {

    @TempDir
    Path tmp;

    static final String BEFORE = "20261126-200000-aaaaaa-users-010";
    static final String AFTER = "20261126-210000-bbbbbb-users-010";
    static final String MANY = FindingsLayer.id("MANY_DB_CALLS", "shop.CartItemRepository.findById()");

    /** The after run: one database call per checkout, no pool wait. */
    static RunStore.RunData fixedRun(String id) {
        return new RunStore.RunData(id, "stepup-level", TestMap.CHECKOUT, 10, 20.0, "2026-11-26T21:00:00Z", 0.1, 200, 2000,
                40.0, 60.0, 0, "2.33.1", 1.0, 0.01,
                List.of(new RunStore.Measured(TestMap.REPO, 1, 2.0, 2.0, 0.05, 200, false)),
                List.of(new RunStore.Observed(TestMap.POSTGRES, 1, 2.0, 0.05)), 0.01, Map.of(), List.of(), null, "unknown", 0L);
    }

    static String proof(String afterRunId, String verdict) {
        return """
                {"type": "tool_result", "at": "2026-11-29T11:25:05Z", "tool": "prove_fix", "result": {
                  "page": "POST /checkout", "ref": "fix/one-query", "what": "branch fix/one-query", "ran": true,
                  "result": "%s", "summary": "Proof (DevBuddy) - branch fix/one-query: %s",
                  "comparedAtUsers": 10, "beforeP95Ms": 210.0, "afterP95Ms": 60.0, "answersSame": true,
                  "testsBefore": {"passed": 4, "failed": 0}, "testsAfter": {"passed": 4, "failed": 0},
                  "beforeRunIds": ["%s"], "afterRunIds": ["%s"],
                  "beforeLevels": [{"users": 10, "runId": "%s"}], "afterLevels": [{"users": 10, "runId": "%s"}]}}
                """.formatted(verdict, verdict, BEFORE, afterRunId, BEFORE, afterRunId);
    }

    static void chat(Path dir, String id, String graph, String... entries) throws Exception {
        Files.createDirectories(dir);
        Files.writeString(dir.resolve(id + ".json"), "{\"id\": \"" + id + "\", \"graphName\": \"" + graph + "\", \"entries\": ["
                + String.join(",", entries) + "]}");
    }

    CypherScript exportWith(Path map) throws Exception {
        List<MapRuns.Run> runs = MapRuns.read(map);
        CypherScript s = new CypherScript();
        RuntimeLayer.add(s, null, runs, List.of(), Map.of());
        seen = FindingsLayer.add(s, runs);
        return s;
    }

    FindingsLayer.Seen seen;

    @Test
    void aFindingGoneInTheAfterRunIsFixedByTheBranch() throws Exception {
        Path map = TestMap.write(tmp.resolve("map.rl"));
        TestMap.addRun(map, TestMap.nightRun(BEFORE, 10, 110, 210));
        TestMap.addRun(map, fixedRun(AFTER));
        Path chats = tmp.resolve("chats");
        chat(chats, "20261129-163643-9b41", "map.rl", proof(AFTER, "PROVEN"));
        chat(chats, "20261129-170000-aaaa", "other-app.rl", proof(AFTER, "PROVEN"));
        CypherScript s = exportWith(map);

        ProofLayer.Counts c = ProofLayer.add(s, chats, "map.rl", seen);
        String text = s.text(List.of());
        assertEquals(1, c.proofs(), "the other app's chat is not read");
        assertTrue(text.contains("CREATE (:Fix {id: 'fix/one-query', branch: 'fix/one-query'});"), text);
        assertTrue(text.contains("CREATE (:Proof {id: '20261129-163643-9b41-proof-1', verdict: 'PROVEN', date: '2026-11-29T11:25:05Z', "
                + "endpoint: 'POST /checkout', users: 10, beforeP95: 210.0, afterP95: 60.0, testsBeforePassed: 4, testsBeforeFailed: 0, "
                + "testsAfterPassed: 4, testsAfterFailed: 0, answersSame: true});"), text);
        assertTrue(text.contains("(b:Proof {id: '20261129-163643-9b41-proof-1'}) CREATE (a)-[:PROVED_BY]->(b);"), text);
        assertTrue(text.contains("(b:Run {id: '" + BEFORE + "'}) CREATE (a)-[:BEFORE]->(b);"), text);
        assertTrue(text.contains("(b:Run {id: '" + AFTER + "'}) CREATE (a)-[:AFTER]->(b);"), text);
        assertTrue(text.contains("(a:Fix {id: 'fix/one-query'}), (b:Finding {id: '" + MANY + "'}) CREATE (a)-[:FIXES]->(b);"), text);
        assertTrue(text.contains("(b:Finding {id: 'POOL_WAIT'}) CREATE (a)-[:FIXES]->(b);"), "the pool wait was gone too");
        assertEquals(2, c.fixesEdges());
        assertEquals(0, c.triedEdges());
        assertFalse(text.contains("TRIED"));
    }

    @Test
    void aNoRealChangeProofGivesTriedNotFixes() throws Exception {
        Path map = TestMap.write(tmp.resolve("map.rl"));
        TestMap.addRun(map, TestMap.nightRun(BEFORE, 10, 110, 210));
        TestMap.addRun(map, fixedRun(AFTER));
        Path chats = tmp.resolve("chats");
        chat(chats, "20261129-163643-9b41", "map.rl", proof(AFTER, "NO REAL CHANGE"));
        CypherScript s = exportWith(map);

        ProofLayer.Counts c = ProofLayer.add(s, chats, "map.rl", seen);
        String text = s.text(List.of());
        assertEquals(0, c.fixesEdges(), "the finding was gone, but the proof says the fix did not work");
        assertFalse(text.contains("FIXES"), text);
        assertEquals(2, c.triedEdges());
        assertTrue(text.contains("(a:Fix {id: 'fix/one-query'}), (b:Finding {id: '" + MANY + "'}) CREATE (a)-[:TRIED]->(b);"), text);
        assertTrue(text.contains("verdict: 'NO REAL CHANGE'"), text);
    }

    @Test
    void aProvenFixWhoseFindingIsStillThereOnlyTried() throws Exception {
        Path map = TestMap.write(tmp.resolve("map.rl"));
        TestMap.addRun(map, TestMap.nightRun(BEFORE, 10, 110, 210));
        TestMap.addRun(map, TestMap.nightRun(AFTER, 10, 100, 190));
        Path chats = tmp.resolve("chats");
        chat(chats, "20261129-163643-9b41", "map.rl", proof(AFTER, "PROVEN"));
        CypherScript s = exportWith(map);
        ProofLayer.Counts c = ProofLayer.add(s, chats, "map.rl", seen);
        assertEquals(0, c.fixesEdges());
        assertEquals(2, c.triedEdges());
    }

    @Test
    void noAfterRunOnTheMapMeansNoFixes() throws Exception {
        Path map = TestMap.write(tmp.resolve("map.rl"));
        TestMap.addRun(map, TestMap.nightRun(BEFORE, 10, 110, 210));
        Path chats = tmp.resolve("chats");
        chat(chats, "20261129-163643-9b41", "map.rl", proof("20261126-220000-cccccc-users-010", "PROVEN"));
        CypherScript s = exportWith(map);

        ProofLayer.Counts c = ProofLayer.add(s, chats, "map.rl", seen);
        String text = s.text(List.of());
        assertEquals(1, c.proofs());
        assertEquals(0, c.fixesEdges());
        assertFalse(text.contains("FIXES"), text);
        assertEquals(2, c.triedEdges(), "both findings were in the before run: the branch tried them");
        assertTrue(text.contains("(b:Finding {id: '" + MANY + "'}) CREATE (a)-[:TRIED]->(b);"), text);
        assertFalse(text.contains("[:AFTER]"), "the after run is not on the export");
        assertTrue(text.contains("[:BEFORE]"));
    }

    @Test
    void aProofWithoutAVerdictOrAMissingValueIsHandled() throws Exception {
        Path map = TestMap.write(tmp.resolve("map.rl"));
        Path chats = tmp.resolve("chats");
        String noVerdict = """
                {"type": "tool_result", "tool": "prove_fix", "result": {"ran": false, "ref": "x", "summary": "not run"}}""";
        String partial = """
                {"type": "tool_result", "tool": "prove_fix", "result": {"ran": true, "ref": "main", "what": "commit main",
                 "result": "BROKE SOMETHING", "summary": "Proof (DevBuddy) - main: BROKE SOMETHING"}}""";
        chat(chats, "20261129-143930-1da0", "map.rl", noVerdict, partial);
        CypherScript s = exportWith(map);
        ProofLayer.Counts c = ProofLayer.add(s, chats, "map.rl", seen);
        String text = s.text(List.of());
        assertEquals(1, c.proofs());
        assertTrue(text.contains("CREATE (:Proof {id: '20261129-143930-1da0-proof-1', verdict: 'BROKE SOMETHING'});"), text);
        assertTrue(text.contains("CREATE (:Fix {id: 'main', ref: 'main'});"), "not a branch: no branch property");
    }
}
