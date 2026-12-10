package com.proofix.agent.relate;

import com.proofix.runner.graph.GraphModel;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * Builds the export from what DevBuddy has, layer by layer. A layer is added only when there is
 * data for it; the result says, per layer, what was added or why it was skipped.
 */
public final class GraphExport {
    private GraphExport() {}

    /**
     * What DevBuddy has for the app. A null field means "not available"; its {@code ...Why} says why.
     *
     * @param code       the code map, scanned fresh from the app folder
     * @param repoTables repository FQN -> table, read from the same code
     * @param runs       the measured runs on the saved map (empty when there is no map)
     * @param levels     the levels of {@code devbuddy test} reports
     * @param chats      the folder of saved chats (proofs)
     * @param mapName    the saved map's file name; chats name the map they ran on
     */
    public record Sources(GraphModel code, String codeWhy, Map<String, String> repoTables, List<MapRuns.Run> runs, String runsWhy,
                          List<RateReports.Level> levels, Path chats, String mapName) {}

    public record Layer(String name, boolean added, String detail) {
        public String line() {
            return name + ": " + (added ? "added - " : "skipped - ") + detail;
        }
    }

    public record Result(CypherScript script, List<Layer> layers) {
        public String text() {
            List<String> header = new ArrayList<>();
            header.add("DevBuddy knowledge graph for Relate (devbuddy graph export). Plain CREATE/MATCH statements.");
            header.add("Only measured numbers; a value that was not measured is left out.");
            for (Layer l : layers) header.add(l.line());
            return script.text(header);
        }
    }

    public static Result build(Sources in) throws ExportGuard.Refused, IOException {
        CypherScript s = new CypherScript();
        List<Layer> layers = new ArrayList<>();

        if (in.code() == null) {
            layers.add(new Layer("L1 code", false, in.codeWhy()));
        } else {
            int endpoints = CodeLayer.add(in.code(), s, new HashMap<>());
            if (endpoints == 0 && s.nodes(CodeLayer.METHOD) == 0) {
                layers.add(new Layer("L1 code", false, "the code map has no endpoints or methods (is it a Spring app?)"));
            } else {
                layers.add(new Layer("L1 code", true, endpoints + " endpoints, " + s.nodes(CodeLayer.METHOD) + " methods, "
                        + s.edges("HANDLED_BY") + " HANDLED_BY, " + s.edges("CALLS") + " CALLS"));
            }
        }

        RuntimeLayer.Counts rt = RuntimeLayer.add(s, in.code(), in.runs(), in.levels(), in.repoTables());
        List<String> notes = new ArrayList<>();
        if (rt.mapRuns() == 0) notes.add("no runs from the map (" + in.runsWhy() + ")");
        if (rt.rateRuns() == 0) notes.add("no devbuddy test report found");
        if (in.repoTables() == null) notes.add("tables not read (no app folder)");
        else if (rt.queries() == 0) notes.add("no Spring Data repository with a known table in the code");
        if (rt.callsOut() == 0) notes.add("the code map shows no outside services");
        if (rt.any()) {
            layers.add(new Layer("L2 runtime", true, rt.mapRuns() + " runs from the map, " + rt.rateRuns() + " rate-test levels, "
                    + rt.queries() + " QUERIES to " + s.nodes(RuntimeLayer.TABLE) + " tables (" + rt.measuredQueries()
                    + " with a measured timesPerRequest), " + rt.callsOut() + " CALLS_OUT"
                    + (notes.isEmpty() ? "" : "; " + String.join("; ", notes))));
        } else {
            layers.add(new Layer("L2 runtime", false, String.join("; ", notes)));
        }

        FindingsLayer.Seen seen = FindingsLayer.add(s, in.runs());
        if (seen.found() > 0) {
            layers.add(new Layer("L3 findings", true, s.nodes(FindingsLayer.FINDING) + " findings, " + seen.found()
                    + " FOUND from " + seen.byRun().size() + " traced runs"));
        } else if (seen.byRun().isEmpty()) {
            layers.add(new Layer("L3 findings", false, "no traced run on the map (findings need a run with traces)"));
        } else {
            layers.add(new Layer("L3 findings", false, "DevBuddy's rules found nothing in " + seen.byRun().size() + " traced runs"));
        }

        if (in.mapName() == null) {
            layers.add(new Layer("L4 proof", false, "no map, so no chats to read proofs from"));
        } else {
            ProofLayer.Counts p = ProofLayer.add(s, in.chats(), in.mapName(), seen);
            if (p.proofs() > 0) {
                layers.add(new Layer("L4 proof", true, p.proofs() + " proofs of " + p.fixes() + " fixes, " + p.fixesEdges()
                        + " FIXES (verdict PROVEN or IMPROVED and the finding gone in the after run), " + p.triedEdges() + " TRIED, " + s.edges("BEFORE") + " BEFORE, "
                        + s.edges("AFTER") + " AFTER"));
            } else {
                layers.add(new Layer("L4 proof", false, "no prove_fix result with a verdict in the chats of this map"));
            }
        }
        return new Result(s, layers);
    }
}
