package com.proofix.agent.relate;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CypherScriptTest {

    @Test
    void quotesBackslashesAndControlCharactersAreEscaped() {
        assertEquals("'it\\'s'", Cypher.string("it's"));
        assertEquals("'a\\\\b'", Cypher.string("a\\b"));
        assertEquals("'\\\\\\''", Cypher.string("\\'"), "a backslash before a quote cannot unescape the quote");
        assertEquals("'x\\ny\\rz\\tw'", Cypher.string("x\ny\rz\tw"));
        assertEquals("'caf\\u00e9 \\u0000'", Cypher.string("caf\u00e9 \u0000"));
        assertEquals("'\"double\"'", Cypher.string("\"double\""));
    }

    @Test
    void everyStringLiteralEndsWhereItShould() {
        for (String s : List.of("'", "''", "\\", "\\\\'", "a'b\\c'd", "');MATCH (n) DETACH DELETE n;//", "\\';")) {
            String lit = Cypher.string(s);
            assertEquals(s, unquote(lit), "round trip of " + lit);
            assertTrue(lit.chars().allMatch(c -> c >= 0x20 && c <= 0x7e), "plain ASCII");
        }
    }

    /** A reader for single-quoted Cypher literals with backslash escapes: stops at the first unescaped quote. */
    static String unquote(String lit) {
        assertEquals('\'', lit.charAt(0));
        StringBuilder b = new StringBuilder();
        for (int i = 1; i < lit.length(); i++) {
            char c = lit.charAt(i);
            if (c == '\'') {
                assertEquals(lit.length() - 1, i, "the literal ended early");
                return b.toString();
            }
            if (c != '\\') {
                b.append(c);
                continue;
            }
            char e = lit.charAt(++i);
            switch (e) {
                case 'n' -> b.append('\n');
                case 'r' -> b.append('\r');
                case 't' -> b.append('\t');
                case 'u' -> {
                    b.append((char) Integer.parseInt(lit.substring(i + 1, i + 5), 16));
                    i += 4;
                }
                default -> b.append(e);
            }
        }
        throw new AssertionError("no closing quote");
    }

    @Test
    void numbersArePlainDecimalAndNeverNaN() {
        assertEquals("1.5", Cypher.value(1.5));
        assertEquals("2.0", Cypher.value(2.0));
        assertEquals("0.0000001", Cypher.value(1e-7));
        assertEquals("12", Cypher.value(12L));
        assertEquals("true", Cypher.value(true));
        assertThrows(IllegalArgumentException.class, () -> Cypher.value(Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> Cypher.value(Double.POSITIVE_INFINITY));
    }

    @Test
    void unmeasuredPropertiesAreLeftOut() {
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("p95", 12.5);
        p.put("p50", null);
        assertEquals("{p95: 12.5}", Cypher.props(p));
    }

    @Test
    void labelsAndKeysMustBePlainNames() {
        CypherScript s = new CypherScript();
        assertThrows(IllegalArgumentException.class, () -> s.node("Bad Label", "x", Map.of()));
        assertThrows(IllegalArgumentException.class, () -> s.node("Method", "x", Map.of("a}", "y")));
    }

    @Test
    void nodesAndEdgesBecomeOneStatementEach() throws Exception {
        CypherScript s = new CypherScript();
        s.node("Endpoint", "GET /a'b", Cypher.map("method", "GET", "path", "/a'b"));
        s.node("Method", "x.Y.m()", Cypher.map("class", "x.Y", "name", "m"));
        s.node("Method", "x.Y.m()", Map.of("class", "ignored", "name", "ignored"));
        s.edge("Endpoint", "GET /a'b", "HANDLED_BY", "Method", "x.Y.m()", Map.of());
        s.edge("Endpoint", "GET /a'b", "HANDLED_BY", "Method", "x.Y.m()", Map.of());
        assertEquals(1, s.nodes("Method"));
        assertEquals(1, s.edges("HANDLED_BY"));
        String text = s.text(List.of("test"));
        assertTrue(text.startsWith("// test\n"));
        assertTrue(text.contains("CREATE (:Endpoint {id: 'GET /a\\'b', method: 'GET', path: '/a\\'b'});"), text);
        assertTrue(text.contains("MATCH (a:Endpoint {id: 'GET /a\\'b'}), (b:Method {id: 'x.Y.m()'}) CREATE (a)-[:HANDLED_BY]->(b);"), text);
        assertFalse(text.contains("ignored"));
        assertThrows(IllegalStateException.class, () -> s.edge("Method", "missing", "CALLS", "Method", "x.Y.m()", Map.of()));
    }

    @Test
    void theGuardRefusesPathsHostsSecretsAndSql() {
        Map<String, String> bad = new LinkedHashMap<>();
        bad.put("C:\\Users\\someone\\app", "Windows drive path");
        bad.put("d:/work/app", "Windows drive path");
        bad.put("\\\\server\\share", "network share path");
        bad.put("/home/someone/app", "home or system folder path");
        bad.put("see /Users/someone/x", "home or system folder path");
        bad.put("jdbc:postgresql://db:5432/x", "address with a scheme");
        bad.put("someone@example", "@");
        bad.put("10.1.2.3", "IP address");
        bad.put("connect to localhost", "localhost");
        bad.put("db.internal", "host name");
        bad.put("api.example.com", "host name");
        bad.put("password=hunter2", "secret");
        bad.put("Bearer abcdefgh12345678", "secret");
        bad.put("ghp_abcdefghijklmnopqrstuvwxyz0123", "secret");
        bad.put("select id, name from cart_item where id = ?", "SQL text");
        bad.put("insert into orders values (1)", "SQL text");
        for (Map.Entry<String, String> e : bad.entrySet()) {
            CypherScript s = new CypherScript();
            ExportGuard.Refused r = assertThrows(ExportGuard.Refused.class,
                    () -> s.node("Finding", "f1", Map.of("summary", e.getKey())), e.getKey());
            assertTrue(r.getMessage().contains(e.getValue()), r.getMessage());
            assertTrue(r.getMessage().contains("Finding 'f1', property summary"), r.getMessage());
            assertTrue(r.getMessage().contains("value hidden, " + e.getKey().length() + " characters"), r.getMessage());
            assertFalse(r.getMessage().contains(e.getKey()), "the raw value is never printed: " + r.getMessage());
            assertEquals(0, s.size(), "nothing is written");
        }
    }

    @Test
    void aBadIdIsNamedByPositionNotByValue() throws Exception {
        CypherScript s = new CypherScript();
        s.node("Method", "a.B.c()", Map.of());
        ExportGuard.Refused r = assertThrows(ExportGuard.Refused.class, () -> s.node("Method", "C:\\x\\Y.m()", Map.of()));
        assertTrue(r.getMessage().startsWith("refused to export: Method node #2, property id looks like a Windows drive path"),
                r.getMessage());
        assertFalse(r.getMessage().contains("C:\\x"));
    }

    @Test
    void codeNamesAndRoutesPass() throws Exception {
        CypherScript s = new CypherScript();
        s.node("Endpoint", "GET /home/feed", Map.of("method", "GET", "path", "/home/feed"));
        s.node("Endpoint", "GET /owners/{ownerId}/pets/{petId}.json", Map.of("path", "/owners/{ownerId}/pets/{petId}.json"));
        s.node("Method", "com.app.web.HomeController.feed(..)", Map.of("class", "com.app.web.HomeController", "name", "feed"));
        s.node("Table", "cart_item", Map.of("name", "cart_item", "source", "code"));
        s.node("Run", "20261129-165213-bb74ef-users-100", Map.of("date", "2026-11-29T11:23:33.378Z", "users", 100L));
        s.node("Finding", "MANY_DB_CALLS x.Repo.findById(..)", Map.of("summary",
                "Many database calls per request - possible N+1 pattern (one call per record); selected from the trace"));
        assertEquals(6, s.size());
    }
}
