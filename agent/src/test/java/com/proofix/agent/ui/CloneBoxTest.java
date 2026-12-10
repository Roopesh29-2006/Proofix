package com.proofix.agent.ui;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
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

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The page's clone box (/repo/clone) takes only a plain https:// URL and never repeats a token. */
class CloneBoxTest {

    private static final ObjectMapper JSON = new ObjectMapper();

    @TempDir
    Path dir;

    @Test
    void localFoldersAndNonHttpsAndTokenUrlsAreRefusedAndNeverEchoed() throws Exception {
        Path folder = Files.createDirectories(dir.resolve("my-app"));
        Files.writeString(folder.resolve("requirements.txt"), "fastapi\n");
        ByteArrayOutputStream sink = new ByteArrayOutputStream();
        try (Page page = Page.start(0, new PrintStream(sink, true, StandardCharsets.UTF_8), Clock.systemUTC())) {
            HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
            for (String source : List.of(folder.toString(), "file:///srv/repo.git", "ssh://example.invalid/r.git",
                    "git@example.invalid:org/r.git", "-uX@example.invalid:x",
                    "https://someone:s3cr3t-token@example.invalid/org/repo.git")) {
                HttpResponse<String> r = http.send(HttpRequest.newBuilder(
                                URI.create("http://127.0.0.1:" + page.server().port() + "/repo/clone"))
                        .header(UiServer.TOKEN_HEADER, page.server().token())
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(JSON.writeValueAsString(Map.of("source", source))))
                        .build(), HttpResponse.BodyHandlers.ofString());
                assertEquals(400, r.statusCode(), source + " -> " + r.body());
                assertFalse(r.body().contains("s3cr3t"), r.body());
            }
            assertFalse(page.workbench().hasClonedRepo(), "nothing was opened");
            String everything = JSON.writeValueAsString(page.events().after(0));
            assertFalse(everything.contains("s3cr3t"), "no event repeats the token");
            assertTrue(page.events().of("repo_analysis").isEmpty());
        }
        assertFalse(sink.toString(StandardCharsets.UTF_8).contains("s3cr3t"), "the terminal never shows it either");
    }

    @Test
    void theTerminalRepoOptionStillOpensALocalFolder() throws Exception {
        Path folder = Files.createDirectories(dir.resolve("my-app"));
        Files.writeString(folder.resolve("requirements.txt"), "fastapi\nuvicorn\n");
        Files.writeString(folder.resolve("main.py"), "from fastapi import FastAPI\napp = FastAPI()\n@app.get('/health')\ndef h(): return {}\n");
        try (TelemetryCollector tc = new TelemetryCollector(0); UiWorkbench wb = new UiWorkbench(new Events(), tc)) {
            Map<String, Object> res = wb.openFromTerminal(folder.toString());
            assertEquals(Boolean.TRUE, res.get("ok"));
            assertTrue(wb.hasClonedRepo());
        }
    }
}
