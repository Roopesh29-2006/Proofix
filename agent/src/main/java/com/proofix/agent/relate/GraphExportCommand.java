package com.proofix.agent.relate;

import com.proofix.agent.setup.ConfigChat;
import com.proofix.agent.setup.DevBuddyConfig;
import com.proofix.agent.setup.InitDetector;
import com.proofix.runner.graph.GraphModel;

import java.io.IOException;
import java.io.PrintStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * {@code devbuddy graph export --config devbuddy.yml --out <name>.rl [--graph <map.rl>]
 * [--report <dir-or-report.json>]... [--relate <path-to-relate>]}: writes {@code <name>.cypher}
 * (plain statements) and builds {@code <name>.rl} from it with the relate command-line tool.
 *
 * <p>The code is scanned fresh from {@code target.appDir}. Runs come from the saved map:
 * {@code --graph}, or the map {@code devbuddy chat --config} keeps for this app. Rate tests come
 * from {@code devbuddy test} reports: {@code --report}, plus {@code devbuddy-reports/} next to the
 * config. Proofs come from DevBuddy's saved chats on that map. The new store is built under a
 * temporary name and only then replaces {@code <name>.rl}.
 */
public final class GraphExportCommand {
    private GraphExportCommand() {}

    public static final String USAGE = "usage: devbuddy graph export --config devbuddy.yml --out <name>.rl [--graph <map.rl>] "
            + "[--report <dir-or-report.json>]... [--relate <path-to-relate>]";

    /** Where DevBuddy keeps its data, and how to reach relate. */
    public record Env(Path cwd, Path dataRoot, Function<String, RelateCli> relate) {}

    public static int run(String[] args, Env env, PrintStream out, PrintStream err) {
        if (args.length < 2 || !args[1].equals("export")) return usage(err, null);
        String config = null;
        String outArg = null;
        String graphArg = null;
        String relateArg = null;
        List<String> reports = new ArrayList<>();
        for (int i = 2; i < args.length; i++) {
            String a = args[i];
            if (!List.of("--config", "--out", "--graph", "--report", "--relate").contains(a)) return usage(err, "unknown option " + a);
            if (i + 1 >= args.length) return usage(err, a + " needs a value");
            String v = args[++i];
            switch (a) {
                case "--config" -> config = v;
                case "--out" -> outArg = v;
                case "--graph" -> graphArg = v;
                case "--report" -> reports.add(v);
                default -> relateArg = v;
            }
        }
        if (config == null) return usage(err, "--config is required");
        if (outArg == null || !outArg.endsWith(".rl") || Path.of(outArg).getFileName().toString().equals(".rl")) {
            return usage(err, "--out must name a file ending in .rl");
        }
        Path cfgFile = env.cwd().resolve(config).toAbsolutePath().normalize();
        DevBuddyConfig c;
        try {
            c = DevBuddyConfig.read(cfgFile);
        } catch (DevBuddyConfig.ConfigException e) {
            err.println("graph export: " + e.getMessage());
            return 2;
        }
        Path cfgDir = cfgFile.getParent();
        Path appDir = c.target().appDir() == null ? null : cfgDir.resolve(c.target().appDir()).normalize();
        Path outRl = env.cwd().resolve(outArg).toAbsolutePath().normalize();
        String base = outRl.getFileName().toString();
        Path outCypher = outRl.resolveSibling(base.substring(0, base.length() - 3) + ".cypher");

        try {
            GraphModel code = null;
            Map<String, String> tables = null;
            String codeWhy;
            if (appDir == null) {
                codeWhy = "target.appDir is not set in the config (a remote app), so there is no code to map";
            } else if (!Files.isDirectory(appDir)) {
                codeWhy = "target.appDir is not a folder";
            } else {
                out.println("Mapping the code in target.appDir...");
                code = InitDetector.scanGraph(appDir);
                tables = TableReader.read(appDir);
                codeWhy = null;
            }

            Path map = graphArg != null ? env.cwd().resolve(graphArg).toAbsolutePath().normalize()
                    : appDir == null ? null : ConfigChat.mapFor(env.dataRoot(), appDir);
            List<MapRuns.Run> runs = List.of();
            String runsWhy;
            String mapName = null;
            if (map == null) {
                out.println("Map: none (give --graph, or target.appDir so DevBuddy can find the map of this app)");
                runsWhy = "no map";
            } else if (!Files.isRegularFile(map)) {
                out.println("Map: " + map + " (not there yet: run `devbuddy chat --config` and a load test first"
                        + (graphArg == null ? ", or give --graph" : "") + ")");
                runsWhy = "the map does not exist yet";
            } else {
                out.println("Map: " + map + (graphArg == null ? " (found for this config)" : " (from --graph)"));
                runs = MapRuns.read(map);
                mapName = map.getFileName().toString();
                runsWhy = runs.isEmpty() ? "the map has no measured runs yet" : null;
            }

            List<Path> reportFiles = new ArrayList<>();
            for (String r : reports) {
                List<Path> found = RateReports.find(env.cwd().resolve(r).toAbsolutePath().normalize());
                if (found.isEmpty()) {
                    err.println("graph export: --report " + r + " holds no report.json");
                    return 2;
                }
                reportFiles.addAll(found);
            }
            for (Path p : RateReports.find(cfgDir.resolve("devbuddy-reports"))) if (!reportFiles.contains(p)) reportFiles.add(p);
            List<RateReports.Level> levels = new ArrayList<>();
            for (Path p : reportFiles) levels.addAll(RateReports.read(p));
            if (!reportFiles.isEmpty()) out.println("Rate-test reports: " + reportFiles.size());

            GraphExport.Result result = GraphExport.build(new GraphExport.Sources(code, codeWhy, tables, runs, runsWhy, levels,
                    env.dataRoot().resolve("chats"), mapName));
            for (GraphExport.Layer l : result.layers()) out.println("  " + l.line());
            if (result.script().size() == 0) {
                err.println("graph export: nothing to export (no layer had data)");
                return 1;
            }

            RelateCli relate = env.relate().apply(relateArg);
            if (relate == null) {
                err.println("graph export: the relate tool was not found (install it, put it on the PATH, or give --relate)");
                return 1;
            }
            Files.createDirectories(outRl.getParent());
            Files.writeString(outCypher, result.text(), StandardCharsets.US_ASCII);
            out.println("Wrote " + outCypher.getFileName() + " (" + result.script().size() + " statements)");

            Path building = outRl.resolveSibling(base.substring(0, base.length() - 3) + ".building.rl");
            deleteStore(building);
            try {
                relate.load(outCypher, building);
                long[] n = relate.count(building);
                long nodes = result.script().totalNodes();
                long rels = result.script().totalEdges();
                if (n[0] != nodes || n[1] != rels) {
                    throw new IOException("the new store has " + n[0] + " nodes and " + n[1] + " relationships, expected "
                            + nodes + " and " + rels);
                }
                deleteStore(outRl);
                Files.move(building, outRl, StandardCopyOption.REPLACE_EXISTING);
                out.println("Built " + outRl.getFileName() + " with relate: " + nodes + " nodes, " + rels + " relationships");
            } finally {
                deleteStore(building);
            }
            return 0;
        } catch (ExportGuard.Refused e) {
            err.println("graph export: " + e.getMessage() + ". Nothing was written.");
            return 1;
        } catch (Exception e) {
            err.println("graph export: " + e.getMessage());
            return 1;
        }
    }

    /** Removes a store: a bundle file or a store folder. */
    static void deleteStore(Path p) throws IOException {
        if (!Files.exists(p)) return;
        if (Files.isDirectory(p)) {
            try (var w = Files.walk(p)) {
                for (Path x : w.sorted(java.util.Comparator.reverseOrder()).toList()) Files.delete(x);
            }
        } else {
            Files.delete(p);
        }
    }

    private static int usage(PrintStream err, String why) {
        if (why != null) err.println("graph export: " + why);
        err.println(USAGE);
        return 2;
    }
}
