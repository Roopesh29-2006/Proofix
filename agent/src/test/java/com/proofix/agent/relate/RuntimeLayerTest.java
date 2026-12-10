package com.proofix.agent.relate;

import com.proofix.agent.TestMap;
import com.proofix.agent.setup.InitDetector;
import com.proofix.runner.graph.GraphModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RuntimeLayerTest {

    @TempDir
    Path tmp;

    @Test
    void tablesComeFromTheEntityOfEachRepository() throws Exception {
        Path app = FixtureApp.create(tmp.resolve("app"));
        assertEquals(Map.of("com.acme.shop.OrderRepository", "purchase_lines", "com.acme.shop.LineNoteRepository", "line_note"),
                TableReader.read(app));
        assertEquals("purchase_order", TableReader.snake("PurchaseOrder"));
        assertEquals("orders", TableReader.snake("orders"));
        assertEquals("url_alias", TableReader.snake("urlAlias"));
    }

    @Test
    void aQuotedOrUnknownTableIsLeftOut() throws Exception {
        Path app = tmp.resolve("odd");
        FixtureApp.write(app, "src/A.java", """
                package p;
                @jakarta.persistence.Entity @jakarta.persistence.Table(name = "\\"Quoted\\"") class A {}
                interface ARepo extends org.springframework.data.jpa.repository.JpaRepository<A, Long> {}
                interface BRepo extends JpaRepository<Missing, Long> {}
                interface CRepo extends MongoRepository<A, String> {}
                """);
        assertEquals(Map.of(), TableReader.read(app));
    }

    @Test
    void mapRunsBecomeRunsWithMeasuredQueries() throws Exception {
        Path map = TestMap.writeWithRun(tmp.resolve("map.rl"));
        CypherScript s = new CypherScript();
        RuntimeLayer.Counts c = RuntimeLayer.add(s, null, MapRuns.read(map), List.of(),
                Map.of("shop.CartItemRepository", "cart_item"));
        String text = s.text(List.of());

        assertEquals(1, c.mapRuns());
        assertTrue(text.contains("CREATE (:Run {id: '" + TestMap.RUN + "', date: '2026-11-25T10:15:00Z', users: 50, seconds: 30.0});"), text);
        assertTrue(text.contains("CREATE (a)-[:TESTED {p95: 499.0, errors: 0}]->(b);"), text);
        assertFalse(text.contains("p50"), "map runs have no measured p50");
        assertTrue(text.contains("CREATE (:Endpoint {id: 'POST /checkout', method: 'POST', path: '/checkout'});"),
                "the measured endpoint is added when there is no code layer");
        assertTrue(text.contains("CREATE (:Table {id: 'cart_item', name: 'cart_item', source: 'code'});"), text);
        assertTrue(text.contains("(a:Method {id: 'shop.CartItemRepository.findById()'}), (b:Table {id: 'cart_item'}) "
                + "CREATE (a)-[:QUERIES {timesPerRequest: 50.0}]->(b);"), text);
        assertEquals(1, c.queries());
        assertEquals(1, c.measuredQueries());
        assertFalse(text.contains("CheckoutService.java"), "no file names");
    }

    @Test
    void theLatestRunGivesTimesPerRequest() throws Exception {
        Path map = TestMap.write(tmp.resolve("map.rl"));
        TestMap.addRun(map, TestMap.nightRun("20261126-200000-aaaaaa-users-010", 10, 100, 150));
        var later = TestMap.nightRun("20261126-200000-aaaaaa-users-020", 20, 200, 300);
        TestMap.addRun(map, new com.proofix.runner.graph.store.RunStore.RunData(later.id(), later.kind(), later.endpointKey(),
                later.users(), later.durationSeconds(), "2026-11-26T21:00:00Z", later.sampleRatio(), later.tracedRequests(),
                later.requests(), later.avgMs(), later.p95Ms(), later.errors(), later.agentVersion(), 1.0, 0.01,
                List.of(new com.proofix.runner.graph.store.RunStore.Measured(TestMap.REPO, 7, 9, 3, 0.05, 100, false)),
                later.observed(), 0.01, Map.of(), later.pooled(), 10L, "not overridden at start", 0L));
        CypherScript s = new CypherScript();
        RuntimeLayer.add(s, null, MapRuns.read(map), List.of(), Map.of("shop.CartItemRepository", "cart_item"));
        assertTrue(s.text(List.of()).contains("[:QUERIES {timesPerRequest: 7.0}]"), s.text(List.of()));
        assertEquals(2, s.nodes("Run"));
    }

    @Test
    void codeRepositoriesWithoutAMeasurementGetQueriesWithoutANumber() throws Exception {
        Path app = FixtureApp.create(tmp.resolve("app"));
        GraphModel code = InitDetector.scanGraph(app);
        CypherScript s = new CypherScript();
        CodeLayer.add(code, s, new HashMap<>());
        RuntimeLayer.Counts c = RuntimeLayer.add(s, code, List.of(), List.of(), TableReader.read(app));
        String text = s.text(List.of());
        assertTrue(c.queries() >= 2, text);
        assertEquals(0, c.measuredQueries());
        assertTrue(text.contains("CREATE (a)-[:QUERIES]->(b);"), text);
        assertFalse(text.contains("timesPerRequest"), "nothing measured, no number");
        assertTrue(text.contains("(b:Table {id: 'purchase_lines'})"), text);
        assertTrue(text.contains("(b:Table {id: 'line_note'})"), text);
    }

    @Test
    void rateTestLevelsBecomeRunsWithMeasuredPercentiles() throws Exception {
        Path dir = tmp.resolve("devbuddy-reports").resolve("20261206-135926");
        Files.createDirectories(dir);
        Path report = dir.resolve("report.json");
        Files.writeString(report, """
                {"measured": {"levels": [
                  {"offeredPerSecond": 25.0, "p50Ms": 12.9, "p95Ms": 21.8, "p99Ms": 26.9,
                   "errors": {"timeout": 0, "4xx": 1, "5xx": 2, "connection": 0},
                   "pages": [{"page": "GET /owners/{ownerId}", "p95Ms": 20.9, "requests": 68, "errors": 3}]}
                ]}}
                """);
        Files.setLastModifiedTime(report, FileTime.from(Instant.parse("2026-12-06T14:00:00Z")));
        assertEquals(List.of(report), RateReports.find(tmp.resolve("devbuddy-reports")));
        List<RateReports.Level> levels = RateReports.read(report);
        CypherScript s = new CypherScript();
        RuntimeLayer.Counts c = RuntimeLayer.add(s, null, List.of(), levels, null);
        String text = s.text(List.of());
        assertEquals(1, c.rateRuns());
        assertTrue(text.contains("CREATE (:Run {id: 'test-20261206-135926-level-1', date: '2026-12-06T14:00:00Z', perSecond: 25.0, "
                + "p50: 12.9, p95: 21.8, p99: 26.9});"), text);
        assertTrue(text.contains("(b:Endpoint {id: 'GET /owners/{ownerId}'}) CREATE (a)-[:TESTED {p95: 20.9, errors: 3}]->(b);"), text);
        assertFalse(text.contains("users"), "a rate test sets a rate, not users");
    }

    @Test
    void outsideServicesComeFromTheCodeMap() throws Exception {
        Map<String, Object> m = Map.of("class", "a.Pay", "name", "charge", "fqn", "a.Pay.charge()");
        GraphModel code = new GraphModel(List.of(
                new GraphModel.Node("Method:a.Pay.charge()", GraphModel.METHOD, m, "r", List.of()),
                new GraphModel.Node("ExternalService:STRIPE", GraphModel.EXTERNAL, Map.of("kind", "STRIPE"), "r", List.of())),
                List.of(new GraphModel.Edge(GraphModel.USES, "Method:a.Pay.charge()", "ExternalService:STRIPE",
                        com.proofix.runner.graph.Certainty.CERTAIN, "r", List.of())), 0, true, List.of());
        CypherScript s = new CypherScript();
        CodeLayer.add(code, s, new HashMap<>());
        RuntimeLayer.Counts c = RuntimeLayer.add(s, code, List.of(), List.of(), null);
        assertEquals(1, c.callsOut());
        assertTrue(s.text(List.of()).contains("(b:OutsideService {id: 'STRIPE'}) CREATE (a)-[:CALLS_OUT]->(b);"));
    }
}
