package com.proofix.agent.relate;

import com.proofix.agent.TestMap;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class FindingsLayerTest {

    @TempDir
    Path tmp;

    @Test
    void threeRunsWithTheSameFindingGiveOneFindingAndThreeFoundEdges() throws Exception {
        Path map = TestMap.write(tmp.resolve("map.rl"));
        for (int users : List.of(10, 25, 50)) {
            TestMap.addRun(map, TestMap.nightRun(String.format("20261126-200000-aaaaaa-users-%03d", users), users, 100 + users, 200 + users));
        }
        List<MapRuns.Run> runs = MapRuns.read(map);
        CypherScript s = new CypherScript();
        RuntimeLayer.add(s, null, runs, List.of(), Map.of());
        int found = FindingsLayer.add(s, runs).found();
        String text = s.text(List.of());

        String many = FindingsLayer.id("MANY_DB_CALLS", "shop.CartItemRepository.findById()");
        assertTrue(text.contains("CREATE (:Finding {id: '" + many + "', kind: 'MANY_DB_CALLS', role: 'possible cause', summary: "
                + "'Many database calls per request - possible N+1 pattern (one database call per record)'});"), text);
        assertEquals(1, count(text, "CREATE (:Finding {id: '" + many + "'"), "one Finding node for the kind and method");
        assertEquals(3, count(text, "(b:Finding {id: '" + many + "'}) CREATE (a)-[:FOUND"), "one FOUND per run");
        assertEquals(1, count(text, "(a:Finding {id: '" + many + "'}), (b:Method {id: 'shop.CartItemRepository.findById()'}) CREATE (a)-[:AT]->(b);"));

        assertEquals(1, count(text, "CREATE (:Finding {id: 'POOL_WAIT',"), "a finding at no method is one node per kind");
        assertEquals(2, s.nodes("Finding"));
        assertEquals(6, found);
        assertEquals(6, s.edges("FOUND"));
    }

    @Test
    void foundCarriesTheMeasuredNumbersAndNoDerivedOnes() throws Exception {
        Path map = TestMap.write(tmp.resolve("map.rl"));
        TestMap.addRun(map, TestMap.nightRun("20261126-200000-aaaaaa-users-010", 10, 110, 210));
        List<MapRuns.Run> runs = MapRuns.read(map);
        CypherScript s = new CypherScript();
        RuntimeLayer.add(s, null, runs, List.of(), Map.of());
        FindingsLayer.add(s, runs);
        String text = s.text(List.of());
        assertTrue(text.contains("CREATE (a)-[:FOUND {callsPerRequest: 52.6, stepCallsPerRequest: 50.0}]->(b);"), text);
        assertFalse(text.contains("msPerCall"));
        assertFalse(text.contains("About "), "no per-run text with numbers in the summary");
    }

    @Test
    void aRunNotInTheExportGetsNoFindings() throws Exception {
        Path map = TestMap.writeWithRun(tmp.resolve("map.rl"));
        CypherScript s = new CypherScript();
        assertEquals(0, FindingsLayer.add(s, MapRuns.read(map)).found());
        assertEquals(0, s.size());
    }

    static int count(String text, String part) {
        int n = 0;
        for (int i = text.indexOf(part); i >= 0; i = text.indexOf(part, i + 1)) n++;
        return n;
    }
}
