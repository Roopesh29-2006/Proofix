package com.proofix.agent.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.proofix.agent.approval.Approver;
import com.proofix.agent.polyglot.PolyglotRepoService;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The endpoint sweep sends only GET unless the person turns writes on AND says yes, and only to this machine. */
class SweepSafetyTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path repo;
    @TempDir
    Path workspace;

    private HttpServer target;
    private final List<String> seen = new CopyOnWriteArrayList<>();

    @BeforeEach
    void startTarget() throws Exception {
        target = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 16);
        target.createContext("/", x -> {
            seen.add(x.getRequestMethod() + " " + x.getRequestURI().getPath());
            x.getRequestBody().readAllBytes();
            byte[] b = "{}".getBytes(StandardCharsets.UTF_8);
            x.sendResponseHeaders(200, b.length);
            try (var o = x.getResponseBody()) {
                o.write(b);
            }
        });
        target.start();
        Files.writeString(repo.resolve("requirements.txt"), "fastapi\nuvicorn\n");
        Files.writeString(repo.resolve("main.py"), "from fastapi import FastAPI\napp = FastAPI()\n"
                + "@app.get('/items')\ndef items(): return []\n"
                + "@app.post('/items')\ndef add(): return {}\n"
                + "@app.put('/items/{id}')\ndef put(id: int): return {}\n"
                + "@app.patch('/items/{id}')\ndef patch(id: int): return {}\n"
                + "@app.delete('/items/{id}')\ndef delete(id: int): return {}\n");
    }

    @AfterEach
    void stopTarget() {
        target.stop(0);
    }

    private String targetBase() {
        return "http://127.0.0.1:" + target.getAddress().getPort();
    }

    private JsonNode body(boolean allowWrites, String baseUrl) {
        return JSON.valueToTree(Map.of("baseUrl", baseUrl, "levels", List.of(1), "targetP95Ms", 1000,
                "allowWrites", allowWrites));
    }

    /** Runs one sweep to its end and returns the methods the target saw. */
    private List<String> sweep(boolean allowWrites, Approver approver) throws Exception {
        Events events = new Events();
        try (TelemetryCollector tc = new TelemetryCollector(0);
             UiWorkbench wb = new UiWorkbench(events, tc, new PolyglotRepoService(workspace), approver)) {
            wb.openFromTerminal(repo.toString());
            Map<String, Object> res = wb.startCheckAll(body(allowWrites, targetBase()), null);
            assertEquals(Boolean.TRUE, res.get("accepted"), String.valueOf(res));
            long deadline = System.currentTimeMillis() + 30_000;
            while (events.of("sweep_done").isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50);
            assertFalse(events.of("sweep_done").isEmpty(), "the sweep finished");
        }
        return seen.stream().map(s -> s.substring(0, s.indexOf(' '))).distinct().toList();
    }

    @Test
    void theDefaultSweepSendsOnlyGetAndAsksNothing() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        List<String> methods = sweep(false, ask -> {
            asked.incrementAndGet();
            return true;
        });
        assertEquals(List.of("GET"), methods, "only GET was sent: " + seen);
        assertEquals(0, asked.get(), "no write question when writes are off");
    }

    @Test
    void writesTurnedOnButAnsweredNoStillSendOnlyGet() throws Exception {
        AtomicInteger asked = new AtomicInteger();
        List<String> methods = sweep(true, ask -> {
            asked.incrementAndGet();
            assertTrue(ask.question().startsWith("Also send write requests (may change data)"), ask.question());
            return false;
        });
        assertEquals(List.of("GET"), methods, "only GET was sent: " + seen);
        assertEquals(1, asked.get());
    }

    @Test
    void writesAreSentOnlyAfterAYes() throws Exception {
        List<String> methods = sweep(true, ask -> true);
        assertTrue(methods.containsAll(List.of("GET", "POST", "PUT", "PATCH", "DELETE")), "all sent after a yes: " + seen);
    }

    @Test
    void theWriteQuestionNamesEveryWriteRoute() {
        String q = new UiWorkbench.WriteProbeAsk(List.of("POST /items", "DELETE /items/{id}")).question();
        assertTrue(q.contains("may change data"), q);
        assertTrue(q.contains("POST /items") && q.contains("DELETE /items/{id}"), q);
        assertTrue(q.endsWith("[y/n] "), q);
    }

    @Test
    void aBaseUrlOffThisMachineIsRefusedBeforeAnythingIsSent() throws Exception {
        Events events = new Events();
        AtomicInteger asked = new AtomicInteger();
        try (TelemetryCollector tc = new TelemetryCollector(0);
             UiWorkbench wb = new UiWorkbench(events, tc, new PolyglotRepoService(workspace), ask -> {
                 asked.incrementAndGet();
                 return true;
             })) {
            wb.openFromTerminal(repo.toString());
            for (String url : List.of("http://example.invalid:8080", "http://10.0.0.1:8080", "file:///tmp/x")) {
                Map<String, Object> res = wb.startCheckAll(body(true, url), null);
                assertEquals(Boolean.FALSE, res.get("accepted"), url);
                assertEquals(Boolean.TRUE, res.get("refused"), url);
                assertTrue(String.valueOf(res.get("why")).startsWith("refused"), String.valueOf(res));
            }
            // a refused URL does not leave the sweep marked as running
            Map<String, Object> ok = wb.startCheckAll(body(false, targetBase()), null);
            assertEquals(Boolean.TRUE, ok.get("accepted"), String.valueOf(ok));
            long deadline = System.currentTimeMillis() + 30_000;
            while (events.of("sweep_done").isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50);
        }
        assertEquals(0, asked.get());
        assertTrue(events.of("sweep_start").size() == 1, "only the loopback sweep started");
    }

    @Test
    void thePageAnswers400ForABaseUrlOffThisMachine() throws Exception {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        try (Page page = Page.start(0, new PrintStream(sink, true, StandardCharsets.UTF_8), Clock.systemUTC())) {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + page.server().port() + "/repo/check-all"))
                    .header(UiServer.TOKEN_HEADER, page.server().token())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(
                            Map.of("baseUrl", "http://example.invalid"))))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(400, r.statusCode(), r.body());
            assertTrue(page.events().of("sweep_start").isEmpty());
        }
        assertTrue(seen.isEmpty());
    }
}
