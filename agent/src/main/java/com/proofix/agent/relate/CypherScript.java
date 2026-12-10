package com.proofix.agent.relate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * The export as plain Cypher: one {@code CREATE} per node and one {@code MATCH ... CREATE} per
 * relationship, each on its own line ending in {@code ;}. Every node has an {@code id} property
 * that is unique within its label; relationships find their ends by label and id. Every string
 * passes {@link ExportGuard} before it is written, and a property that was not measured (null) is
 * left out.
 */
public final class CypherScript {

    private final List<String> lines = new ArrayList<>();
    private final Map<String, Map<String, Integer>> ids = new HashMap<>();
    private final Map<String, Integer> nodeCounts = new LinkedHashMap<>();
    private final Map<String, Integer> edgeCounts = new LinkedHashMap<>();
    private final Set<List<String>> edgeKeys = new java.util.HashSet<>();

    /** Endpoint URL paths: checked as routes, not as folders. */
    private static final Set<String> URL_PATHS = Set.of("Endpoint.path", "Endpoint.id");

    public boolean has(String label, String id) {
        return ids.getOrDefault(label, Map.of()).containsKey(id);
    }

    /** Adds a node once; a second call with the same label and id is ignored (the first one wins). */
    public void node(String label, String id, Map<String, Object> props) throws ExportGuard.Refused {
        Cypher.name(label);
        if (has(label, id)) return;
        int n = nodeCounts.getOrDefault(label, 0) + 1;
        String place = label + " node #" + n;
        check(place + ", property id", label + ".id", id);
        place = label + " " + Cypher.string(id);
        Map<String, Object> all = new LinkedHashMap<>();
        all.put("id", id);
        for (Map.Entry<String, Object> e : props.entrySet()) {
            if (e.getKey().equals("id")) throw new IllegalArgumentException("id is given separately");
            if (e.getValue() instanceof String s) check(place + ", property " + Cypher.name(e.getKey()), label + "." + e.getKey(), s);
            all.put(e.getKey(), e.getValue());
        }
        lines.add("CREATE (:" + label + " " + Cypher.props(all) + ");");
        ids.computeIfAbsent(label, k -> new HashMap<>()).put(id, n);
        nodeCounts.put(label, n);
    }

    /** Adds a relationship between two nodes already added; a repeat (same type and ends) is ignored. */
    public void edge(String fromLabel, String fromId, String type, String toLabel, String toId, Map<String, Object> props)
            throws ExportGuard.Refused {
        Cypher.name(type);
        if (!has(fromLabel, fromId) || !has(toLabel, toId)) {
            throw new IllegalStateException("a " + type + " relationship needs both nodes added first");
        }
        if (!edgeKeys.add(List.of(type, fromLabel, fromId, toLabel, toId))) return;
        for (Map.Entry<String, Object> e : props.entrySet()) {
            if (e.getValue() instanceof String s) {
                check(type + " from " + fromLabel + " " + Cypher.string(fromId) + ", property " + Cypher.name(e.getKey()),
                        type + "." + e.getKey(), s);
            }
        }
        String rel = props.values().stream().allMatch(v -> v == null) ? "" : " " + Cypher.props(props);
        lines.add("MATCH (a:" + Cypher.name(fromLabel) + " {id: " + Cypher.string(fromId) + "}), (b:" + Cypher.name(toLabel)
                + " {id: " + Cypher.string(toId) + "}) CREATE (a)-[:" + type + rel + "]->(b);");
        edgeCounts.merge(type, 1, Integer::sum);
    }

    private static void check(String place, String property, String value) throws ExportGuard.Refused {
        ExportGuard.check(place, value, URL_PATHS.contains(property));
    }

    public int nodes(String label) {
        return nodeCounts.getOrDefault(label, 0);
    }

    public int edges(String type) {
        return edgeCounts.getOrDefault(type, 0);
    }

    public long totalNodes() {
        return nodeCounts.values().stream().mapToLong(Integer::longValue).sum();
    }

    public long totalEdges() {
        return edgeCounts.values().stream().mapToLong(Integer::longValue).sum();
    }

    public int size() {
        return lines.size();
    }

    /** The script: a comment header, then one statement per line. */
    public String text(List<String> header) {
        StringBuilder b = new StringBuilder();
        for (String h : header) {
            for (char c : h.toCharArray()) if (c < 0x20 || c > 0x7e) throw new IllegalArgumentException("header must be printable ASCII");
            b.append("// ").append(h).append('\n');
        }
        for (String l : lines) b.append(l).append('\n');
        return b.toString();
    }
}
