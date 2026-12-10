package com.proofix.agent.relate;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.proofix.agent.proof.ProofVerdict;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

import static com.proofix.agent.relate.Cypher.map;

/**
 * L4, the proofs DevBuddy ran ({@code prove_fix} results saved in the chats of this map):
 * {@code (:Fix {branch})-[:PROVED_BY]->(:Proof {verdict, date, endpoint, users, beforeP95, afterP95,
 * testsBeforePassed, testsBeforeFailed, testsAfterPassed, testsAfterFailed, answersSame})}, with
 * {@code (:Proof)-[:BEFORE]->(:Run)} and {@code -[:AFTER]->(:Run)} for the runs on the export, and
 * {@code (:Fix)-[:FIXES]->(:Finding)} only when the proof agrees: its verdict is PROVEN or IMPROVED,
 * and the finding was found in the before run at the compared users and not in the traced after
 * run at the same users. Any other proof of a finding that was in the before run gives
 * {@code (:Fix)-[:TRIED]->(:Finding)} (the verdict on the Proof says how it went). Only proofs
 * that reached a verdict count; a value the proof did not measure is left out.
 */
public final class ProofLayer {
    private ProofLayer() {}

    public static final String FIX = "Fix";
    public static final String PROOF = "Proof";
    static final String TOOL = "prove_fix";
    private static final Pattern CHAT_ID = Pattern.compile("[0-9]{8}-[0-9]{6}-[0-9a-f]{4,8}");

    public record Counts(int proofs, int fixes, int fixesEdges, int triedEdges) {}

    /** Verdicts that say the fix worked. */
    static final Set<String> WORKED = Set.of(ProofVerdict.Kind.PROVEN.label, ProofVerdict.Kind.IMPROVED.label);

    /** The proofs in the chats under {@code chats} whose map file is named {@code mapName}. */
    public static Counts add(CypherScript s, Path chats, String mapName, FindingsLayer.Seen seen) throws IOException, ExportGuard.Refused {
        int proofs = 0;
        if (chats == null || !Files.isDirectory(chats)) return new Counts(0, 0, 0, 0);
        List<Path> files;
        try (var l = Files.list(chats)) {
            files = l.filter(p -> p.getFileName().toString().endsWith(".json")).sorted().toList();
        }
        ObjectMapper json = new ObjectMapper();
        for (Path f : files) {
            Map<?, ?> chat;
            try {
                chat = json.readValue(f.toFile(), Map.class);
            } catch (IOException e) {
                continue;
            }
            if (!mapName.equals(chat.get("graphName")) || !(chat.get("entries") instanceof List<?> entries)) continue;
            String chatId = chat.get("id") instanceof String id && CHAT_ID.matcher(id).matches() ? id : null;
            if (chatId == null) continue;
            int n = 0;
            for (Object o : entries) {
                if (!(o instanceof Map<?, ?> e) || !"tool_result".equals(e.get("type")) || !TOOL.equals(e.get("tool"))
                        || !(e.get("result") instanceof Map<?, ?> r)) {
                    continue;
                }
                if (!Boolean.TRUE.equals(r.get("ran")) || !(r.get("result") instanceof String verdict)
                        || !(r.get("summary") instanceof String sum) || !sum.startsWith(ProofVerdict.HEADING)
                        || !(r.get("ref") instanceof String ref)) {
                    continue;
                }
                String proofId = chatId + "-proof-" + (++n);
                Map<?, ?> tb = r.get("testsBefore") instanceof Map<?, ?> m ? m : Map.of();
                Map<?, ?> ta = r.get("testsAfter") instanceof Map<?, ?> m ? m : Map.of();
                Long users = lng(r.get("comparedAtUsers"));
                s.node(PROOF, proofId, map("verdict", verdict, "date", e.get("at") instanceof String at ? at : null,
                        "endpoint", r.get("page") instanceof String p ? p : null, "users", users,
                        "beforeP95", RateReports.num(r.get("beforeP95Ms")), "afterP95", RateReports.num(r.get("afterP95Ms")),
                        "testsBeforePassed", lng(tb.get("passed")), "testsBeforeFailed", lng(tb.get("failed")),
                        "testsAfterPassed", lng(ta.get("passed")), "testsAfterFailed", lng(ta.get("failed")),
                        "answersSame", r.get("answersSame") instanceof Boolean b ? b : null));
                String what = r.get("what") instanceof String w ? w : "";
                s.node(FIX, ref, map("branch", what.startsWith("branch ") ? ref : null, "ref", what.startsWith("branch ") ? null : ref));
                s.edge(FIX, ref, "PROVED_BY", PROOF, proofId, Map.of());
                proofs++;
                for (String id : strings(r.get("beforeRunIds"))) {
                    if (s.has(RuntimeLayer.RUN, id)) s.edge(PROOF, proofId, "BEFORE", RuntimeLayer.RUN, id, Map.of());
                }
                for (String id : strings(r.get("afterRunIds"))) {
                    if (s.has(RuntimeLayer.RUN, id)) s.edge(PROOF, proofId, "AFTER", RuntimeLayer.RUN, id, Map.of());
                }
                if (users == null || seen == null) continue;
                String before = runAt(r.get("beforeLevels"), users);
                String after = runAt(r.get("afterLevels"), users);
                Set<String> was = before == null ? null : seen.byRun().get(before);
                Set<String> now = after == null ? null : seen.byRun().get(after);
                if (was == null) continue;
                boolean worked = WORKED.contains(verdict);
                for (String finding : was) {
                    boolean gone = now != null && !now.contains(finding);
                    String type = worked && gone ? "FIXES" : "TRIED";
                    s.edge(FIX, ref, type, FindingsLayer.FINDING, finding, Map.of());
                }
            }
        }
        return new Counts(proofs, s.nodes(FIX), s.edges("FIXES"), s.edges("TRIED"));
    }

    /** The run id of the level at {@code users}, or null. */
    static String runAt(Object levels, long users) {
        if (!(levels instanceof List<?> l)) return null;
        for (Object o : l) {
            if (o instanceof Map<?, ?> m && m.get("users") instanceof Number u && u.longValue() == users
                    && m.get("runId") instanceof String id) {
                return id;
            }
        }
        return null;
    }

    private static List<String> strings(Object o) {
        List<String> out = new ArrayList<>();
        if (o instanceof List<?> l) for (Object x : l) if (x instanceof String s) out.add(s);
        return out;
    }

    private static Long lng(Object o) {
        return o instanceof Number x ? x.longValue() : null;
    }
}
