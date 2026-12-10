package com.proofix.agent.relate;

import com.proofix.runner.graph.GraphModel;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static com.proofix.agent.relate.Cypher.map;

/**
 * L2, what was measured:
 * <ul>
 *   <li>{@code (:Run {id, date, users, seconds})-[:TESTED {p95, errors}]->(:Endpoint)} for each run on
 *       the map (no p50: map runs do not record one), and
 *       {@code (:Run {id, date, perSecond, p50, p95, p99})-[:TESTED {p95, errors}]->(:Endpoint)} for each
 *       level of a {@code devbuddy test} report (no users: those tests set a request rate);</li>
 *   <li>{@code (:Method)-[:QUERIES {timesPerRequest}]->(:Table {name, source: 'code'})}: the table comes
 *       from the code ({@link TableReader}); {@code timesPerRequest} is the method's measured calls per
 *       request in the latest run that measured it, and is left out for a method never measured;</li>
 *   <li>{@code (:Method)-[:CALLS_OUT]->(:OutsideService {name})} from the code map's outside services
 *       (DevBuddy measures no numbers for them, so the relationship has none).</li>
 * </ul>
 */
public final class RuntimeLayer {
    private RuntimeLayer() {}

    public static final String RUN = "Run";
    public static final String TABLE = "Table";
    public static final String OUTSIDE = "OutsideService";

    /** What was added, for the command's report. */
    public record Counts(int mapRuns, int rateRuns, int queries, int measuredQueries, int callsOut) {
        public boolean any() {
            return mapRuns + rateRuns + queries + callsOut > 0;
        }
    }

    /**
     * @param code       the code map (null when there is none)
     * @param repoTables repository FQN -> table (null when the code could not be read)
     */
    public static Counts add(CypherScript s, GraphModel code, List<MapRuns.Run> runs, List<RateReports.Level> levels,
                             Map<String, String> repoTables) throws ExportGuard.Refused {
        Map<String, Object> methodClass = new TreeMap<>(); // export id -> class
        if (code != null) {
            for (GraphModel.Node n : code.nodes()) {
                if (n.label().equals(GraphModel.METHOD)) methodClass.put(CodeLayer.methodId(n.key()), n.props().get("class"));
            }
        }
        Map<String, Double> latestCalls = new LinkedHashMap<>();
        int mapRuns = 0;
        for (MapRuns.Run r : runs) {
            Map<?, ?> run = r.run();
            if (run == null) continue;
            String ep = endpoint(s, r.method(), r.path());
            s.node(RUN, r.id(), map("date", str(run.get("startedAt")), "users", lng(run.get("users")),
                    "seconds", RateReports.num(run.get("durationSeconds"))));
            s.edge(RUN, r.id(), "TESTED", CodeLayer.ENDPOINT, ep, map("p95", RateReports.num(run.get("p95Ms")),
                    "errors", lng(run.get("errors"))));
            mapRuns++;
            for (Map<?, ?> h : r.hotspots()) {
                if (!"Method".equals(h.get("label")) || !(h.get("key") instanceof String key)) continue;
                String id = CodeLayer.methodId(key);
                methodClass.putIfAbsent(id, h.get("class"));
                if (!s.has(CodeLayer.METHOD, id)) CodeLayer.addMethod(s, id, h.get("class"), h.get("name"));
                Double calls = RateReports.num(h.get("callsPerRequest"));
                if (calls != null) latestCalls.put(id, calls);
            }
        }
        int rateRuns = 0;
        for (RateReports.Level lv : levels) {
            s.node(RUN, lv.id(), map("date", lv.date(), "perSecond", lv.perSecond(), "p50", lv.p50Ms(), "p95", lv.p95Ms(),
                    "p99", lv.p99Ms()));
            for (RateReports.Page p : lv.pages()) {
                s.edge(RUN, lv.id(), "TESTED", CodeLayer.ENDPOINT, endpoint(s, p.method(), p.path()),
                        map("p95", p.p95Ms(), "errors", p.errors()));
            }
            rateRuns++;
        }
        int queries = 0;
        int measured = 0;
        if (repoTables != null) {
            for (Map.Entry<String, Object> m : methodClass.entrySet()) {
                String table = m.getValue() instanceof String c ? repoTables.get(c) : null;
                if (table == null || !s.has(CodeLayer.METHOD, m.getKey())) continue;
                s.node(TABLE, table, map("name", table, "source", "code"));
                Double calls = latestCalls.get(m.getKey());
                s.edge(CodeLayer.METHOD, m.getKey(), "QUERIES", TABLE, table, map("timesPerRequest", calls));
                queries++;
                if (calls != null) measured++;
            }
        }
        int callsOut = 0;
        if (code != null) {
            Map<String, GraphModel.Node> byKey = new HashMap<>();
            for (GraphModel.Node n : code.nodes()) byKey.put(n.key(), n);
            List<GraphModel.Edge> uses = new ArrayList<>();
            for (GraphModel.Edge e : code.edges()) {
                GraphModel.Node to = byKey.get(e.to());
                GraphModel.Node from = byKey.get(e.from());
                if (e.type().equals(GraphModel.USES) && to != null && from != null && to.label().equals(GraphModel.EXTERNAL)
                        && from.label().equals(GraphModel.METHOD)) {
                    uses.add(e);
                }
            }
            for (GraphModel.Edge e : uses) {
                String id = CodeLayer.methodId(e.from());
                if (!(byKey.get(e.to()).props().get("kind") instanceof String name) || !s.has(CodeLayer.METHOD, id)) continue;
                s.node(OUTSIDE, name, map("name", name));
                s.edge(CodeLayer.METHOD, id, "CALLS_OUT", OUTSIDE, name, Map.of());
                callsOut++;
            }
        }
        return new Counts(mapRuns, rateRuns, queries, measured, callsOut);
    }

    /** The endpoint's export id; the endpoint is added when the code layer did not have it (it was measured). */
    private static String endpoint(CypherScript s, String method, String path) throws ExportGuard.Refused {
        String id = CodeLayer.endpointId(method, path);
        if (!s.has(CodeLayer.ENDPOINT, id)) s.node(CodeLayer.ENDPOINT, id, map("method", method, "path", path));
        return id;
    }

    private static String str(Object o) {
        return o instanceof String x ? x : null;
    }

    private static Long lng(Object o) {
        return o instanceof Number x ? x.longValue() : null;
    }
}
