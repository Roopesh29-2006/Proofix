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

/** A load test asked for in the chat starts only after a yes from the approver; keywords alone start nothing. */
class ChatLoadApprovalTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path repo;
    @TempDir
    Path workspace;

    private HttpServer target;
    private final AtomicInteger requests = new AtomicInteger();

    @BeforeEach
    void startTarget() throws Exception {
        target = HttpServer.create(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 16);
        target.createContext("/", x -> {
            requests.incrementAndGet();
            x.getRequestBody().readAllBytes();
            x.sendResponseHeaders(200, -1);
            x.close();
        });
        target.start();
        Files.writeString(repo.resolve("requirements.txt"), "fastapi\nuvicorn\n");
        Files.writeString(repo.resolve("main.py"),
                "from fastapi import FastAPI\napp = FastAPI()\n@app.get('/health')\ndef h(): return {}\n");
    }

    @AfterEach
    void stopTarget() {
        target.stop(0);
    }

    private JsonNode context() {
        return JSON.valueToTree(Map.of("baseUrl", "http://127.0.0.1:" + target.getAddress().getPort(),
                "path", "/health", "secondsPerLevel", 2));
    }

    private static void waitFor(Events events, String type) throws InterruptedException {
        long deadline = System.currentTimeMillis() + 30_000;
        while (events.of(type).isEmpty() && System.currentTimeMillis() < deadline) Thread.sleep(50);
        assertFalse(events.of(type).isEmpty(), "expected a " + type + " event");
    }

    /** Asks in the chat and waits until the workbench has finished with the question. */
    private Events ask(String question, Approver approver) throws Exception {
        Events events = new Events();
        try (TelemetryCollector tc = new TelemetryCollector(0);
             UiWorkbench wb = new UiWorkbench(events, tc, new PolyglotRepoService(workspace), approver)) {
            wb.openFromTerminal(repo.toString());
            int before = requests.get();
            assertEquals(0, before);
            Map<String, Object> res = wb.handleChatQuestion(question, context());
            assertEquals(Boolean.TRUE, res.get("accepted"), String.valueOf(res));
            waitFor(events, "agent");
            long deadline = System.currentTimeMillis() + 30_000;
            while (!events.of("busy").isEmpty()
                    && Boolean.TRUE.equals(events.of("busy").get(events.of("busy").size() - 1).get("busy"))
                    && System.currentTimeMillis() < deadline) {
                Thread.sleep(50);
            }
        }
        return events;
    }

    @Test
    void aChatMessageWithTestInItStartsNoLoadWithoutAYes() throws Exception {
        List<Approver.Ask> asked = new CopyOnWriteArrayList<>();
        Events events = ask("test checkout with 5 users", a -> {
            asked.add(a);
            return false;
        });
        assertEquals(1, asked.size(), "the approver was asked once");
        assertTrue(asked.get(0) instanceof Approver.Proposal, "the same proposal the agent path uses");
        Approver.Proposal p = (Approver.Proposal) asked.get(0);
        assertEquals("GET /health", p.page());
        assertEquals(List.of(5), p.levels());
        assertEquals(0, requests.get(), "no request was sent after a no");
        assertTrue(events.of("verdict").isEmpty());
        String reply = String.valueOf(events.of("agent").get(0).get("text"));
        assertTrue(reply.startsWith("Not run"), reply);
    }

    @Test
    void theTestRunsAfterAYes() throws Exception {
        Events events = ask("test with 2 users", a -> true);
        assertTrue(requests.get() > 0, "the load test ran");
        assertFalse(events.of("verdict").isEmpty());
    }

    @Test
    void aSweepAskedForInTheChatNeedsAYesToo() throws Exception {
        List<Approver.Ask> asked = new CopyOnWriteArrayList<>();
        Events events = ask("check all endpoints", a -> {
            asked.add(a);
            return false;
        });
        assertEquals(1, asked.size());
        assertTrue(asked.get(0).question().contains("load-test"), asked.get(0).question());
        assertEquals(0, requests.get(), "not even a probe was sent after a no");
        assertTrue(events.of("sweep_done").isEmpty());
    }

    @Test
    void theRampFromTheQuestionNeverAsksForMoreThanTheLoadLimit() {
        List<Integer> ramp = UiWorkbench.extractRampFromQuestion("can it handle 500 users");
        assertEquals(com.proofix.runner.angio.LoadGenerator.MAX_USERS, ramp.get(ramp.size() - 1));
    }

    @Test
    void inThePageTheTestWaitsForTheApprovalCard() throws Exception {
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        try (Page page = Page.start(0, new PrintStream(sink, true, StandardCharsets.UTF_8), Clock.systemUTC())) {
            page.workbench().openFromTerminal(repo.toString());
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            Map<String, Object> body = new java.util.LinkedHashMap<>(JSON.convertValue(context(), Map.class));
            body.put("text", "test with 3 users");
            HttpResponse<String> r = http.send(HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + page.server().port() + "/ask"))
                    .header(UiServer.TOKEN_HEADER, page.server().token())
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(body)))
                    .build(), HttpResponse.BodyHandlers.ofString());
            assertEquals(202, r.statusCode(), r.body());
            waitFor(page.events(), "approval");
            Thread.sleep(500);
            assertEquals(0, requests.get(), "nothing is sent while the card waits");
            String id = String.valueOf(page.events().of("approval").get(0).get("id"));
            assertTrue(page.approver().answer(id, false));
            waitFor(page.events(), "agent");
            assertEquals(0, requests.get(), "nothing was sent after the no");
        }
    }
}
