package com.proofix.agent.relate;

import com.proofix.runner.graph.store.GraphQueries;
import com.proofix.runner.graph.store.GraphStore;
import com.proofix.runner.graph.store.RunQueries;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * The measured runs on a DevBuddy code map, read with the runner's own read-only queries: every
 * run ({@link RunQueries#runs}) with its full measurement ({@link RunQueries#hotspots}), oldest
 * first. The same answers feed the runtime layer and, through DevBuddy's own rules, the findings.
 */
public final class MapRuns {
    private MapRuns() {}

    /** One run: its endpoint ("POST /path") and the hotspots answer for it. */
    public record Run(String id, String method, String path, Map<String, Object> answer) {
        public Map<?, ?> run() {
            return (Map<?, ?>) answer.get("run");
        }

        public List<Map<?, ?>> hotspots() {
            List<Map<?, ?>> out = new ArrayList<>();
            if (answer.get("hotspots") instanceof List<?> l) for (Object o : l) if (o instanceof Map<?, ?> m) out.add(m);
            return out;
        }
    }

    public static List<Run> read(Path map) throws GraphStore.GraphStoreException, GraphQueries.QuestionException {
        List<Run> out = new ArrayList<>();
        for (Object o : (List<?>) RunQueries.runs(map).get("runs")) {
            Map<?, ?> r = (Map<?, ?>) o;
            String id = String.valueOf(r.get("id"));
            String endpoint = String.valueOf(r.get("endpoint"));
            int sp = endpoint.indexOf(' ');
            if (sp < 0) continue;
            String method = endpoint.substring(0, sp);
            String path = endpoint.substring(sp + 1);
            out.add(new Run(id, method, path, RunQueries.hotspots(map, method, path, id)));
        }
        return out;
    }
}
