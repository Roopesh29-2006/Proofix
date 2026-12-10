package com.proofix.agent.relate;

import com.proofix.agent.findings.Finding;
import com.proofix.agent.findings.Findings;
import com.proofix.runner.graph.GraphModel;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * L3, what DevBuddy's own rules ({@link Findings}) found in each measured run:
 * {@code (:Run)-[:FOUND {measured numbers}]->(:Finding {kind, role, summary})-[:AT]->(:Method)}.
 * There is one Finding per kind and method (per kind alone when it names no method); every run
 * that saw it links to it. The summary has no numbers (they differ per run); the numbers the rule
 * measured in that run go on the FOUND relationship.
 */
public final class FindingsLayer {
    private FindingsLayer() {}

    public static final String FINDING = "Finding";

    /** Numbers a finding computes from others (not measured themselves): left out. */
    static final Set<String> DERIVED = Set.of("msPerCall");

    /** Kind -> a summary without numbers. Unknown kinds use the kind itself. */
    static final Map<String, String> SUMMARY = Map.of(
            Findings.MANY_DB_CALLS, "Many database calls per request - possible N+1 pattern (one database call per record)",
            Findings.POOL_WAIT, "Requests wait for a free database connection",
            Findings.SLOW_DB_STEP, "A database step takes long per call - possible slow database step",
            Findings.UNEXPLAINED_TIME, "Part of the request time could not be matched to any traced call");

    /** The export id of a finding: kind, plus the method it is at. */
    public static String id(String kind, String methodId) {
        return methodId == null ? kind : kind + " at " + methodId;
    }

    /**
     * What the rules found per run: run id -> finding ids, for every traced run in the export (a run
     * with no traced requests is not in it: nothing could be found, so nothing is known).
     */
    public record Seen(Map<String, Set<String>> byRun, int found) {}

    /** Adds the findings. Runs must already be in the script. */
    public static Seen add(CypherScript s, List<MapRuns.Run> runs) throws ExportGuard.Refused {
        int found = 0;
        Map<String, Set<String>> byRun = new LinkedHashMap<>();
        for (MapRuns.Run r : runs) {
            if (!s.has(RuntimeLayer.RUN, r.id())) continue;
            if (r.run() == null || !(r.run().get("tracedRequests") instanceof Number t) || t.longValue() <= 0) continue;
            Set<String> seen = new java.util.TreeSet<>();
            byRun.put(r.id(), seen);
            for (Finding f : Findings.from(r.answer())) {
                String method = method(f, r);
                String id = id(f.kind(), method);
                Map<String, Object> props = new LinkedHashMap<>();
                props.put("kind", f.kind());
                props.put("role", f.role());
                props.put("summary", SUMMARY.getOrDefault(f.kind(), f.kind()));
                s.node(FINDING, id, props);
                if (method != null && s.has(CodeLayer.METHOD, method)) s.edge(FINDING, id, "AT", CodeLayer.METHOD, method, Map.of());
                Map<String, Object> numbers = new LinkedHashMap<>();
                for (Map.Entry<String, Double> n : new TreeMap<>(f.numbers()).entrySet()) {
                    if (!DERIVED.contains(n.getKey()) && Double.isFinite(n.getValue())) numbers.put(n.getKey(), n.getValue());
                }
                s.edge(RuntimeLayer.RUN, r.id(), "FOUND", FINDING, id, numbers);
                seen.add(id);
                found++;
            }
        }
        return new Seen(byRun, found);
    }

    /** The method the finding points at: the last Method in its evidence (the busiest step for many calls), if on the export. */
    static String method(Finding f, MapRuns.Run r) {
        List<String> methods = new ArrayList<>();
        for (Finding.Evidence e : f.evidence()) {
            if (e.node() != null && e.node().startsWith(GraphModel.METHOD + ":")) methods.add(CodeLayer.methodId(e.node()));
        }
        return methods.isEmpty() ? null : methods.get(methods.size() - 1);
    }
}
