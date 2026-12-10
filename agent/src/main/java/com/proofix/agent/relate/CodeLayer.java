package com.proofix.agent.relate;

import com.proofix.runner.graph.GraphModel;

import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * L1, the code: {@code (:Endpoint {method, path})-[:HANDLED_BY]->(:Method {class, name})} and
 * {@code (:Method)-[:CALLS]->(:Method)}, from DevBuddy's code map. Only these properties are
 * copied; file names, lines, commit SHAs and evidence stay out.
 */
public final class CodeLayer {
    private CodeLayer() {}

    public static final String ENDPOINT = "Endpoint";
    public static final String METHOD = "Method";

    /** The export id of an endpoint: "GET /path". */
    public static String endpointId(String method, String path) {
        return method + " " + path;
    }

    /** The export id of a method: its fully qualified name with parameters, as on the code map. */
    public static String methodId(String mapKey) {
        return mapKey.startsWith(GraphModel.METHOD + ":") ? mapKey.substring(GraphModel.METHOD.length() + 1) : mapKey;
    }

    public static void addMethod(CypherScript s, String id, Object cls, Object name) throws ExportGuard.Refused {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("class", cls instanceof String c ? c : null);
        p.put("name", name instanceof String n ? n : null);
        s.node(METHOD, id, p);
    }

    /** Adds the code; returns the number of endpoints (0 = nothing to add). Map keys -> export ids go into {@code ids}. */
    public static int add(GraphModel code, CypherScript s, Map<String, String> ids) throws ExportGuard.Refused {
        Map<String, GraphModel.Node> byKey = new HashMap<>();
        for (GraphModel.Node n : code.nodes()) byKey.put(n.key(), n);
        int endpoints = 0;
        for (GraphModel.Node n : code.nodes()) {
            if (n.label().equals(GraphModel.ENDPOINT) && n.props().get("method") instanceof String m
                    && n.props().get("path") instanceof String p) {
                String id = endpointId(m, p);
                Map<String, Object> props = new LinkedHashMap<>();
                props.put("method", m);
                props.put("path", p);
                s.node(ENDPOINT, id, props);
                ids.put(n.key(), id);
                endpoints++;
            } else if (n.label().equals(GraphModel.METHOD)) {
                String id = methodId(n.key());
                addMethod(s, id, n.props().get("class"), n.props().get("name"));
                ids.put(n.key(), id);
            }
        }
        for (GraphModel.Edge e : code.edges()) {
            String from = ids.get(e.from());
            String to = ids.get(e.to());
            if (from == null || to == null) continue;
            String fl = byKey.get(e.from()).label();
            if (!byKey.get(e.to()).label().equals(GraphModel.METHOD)) continue;
            if (e.type().equals(GraphModel.HANDLED_BY) && fl.equals(GraphModel.ENDPOINT)) {
                s.edge(ENDPOINT, from, "HANDLED_BY", METHOD, to, Map.of());
            } else if (e.type().equals(GraphModel.CALLS) && fl.equals(GraphModel.METHOD)) {
                s.edge(METHOD, from, "CALLS", METHOD, to, Map.of());
            }
        }
        return endpoints;
    }
}
