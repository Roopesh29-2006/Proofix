package com.proofix.agent.ui;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The CPU graph's two lines are the whole machine (getCpuLoad) and DevBuddy's own JVM (getProcessCpuLoad).
 * Neither is the app under test, so no label may call one "OS CPU", "Process CPU" or the app's CPU.
 */
class CpuLabelsTest {

    private static final Pattern OLD_OR_WRONG = Pattern.compile("(?i)\\bOS CPU\\b|\\bProcess CPU\\b|\\bHost CPU\\b|\\bapp(?:'s)? CPU\\b");

    private static String page(String name) throws IOException {
        try (InputStream in = UiServer.class.getResourceAsStream("/ui/" + name)) {
            assertNotNull(in, name);
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test
    void theTilesAndTheLegendSayWholeMachineAndDevBuddy() throws IOException {
        String html = page("index.html");
        assertTrue(html.contains(">Whole machine CPU<"), "tile label");
        assertTrue(html.contains(">DevBuddy CPU<"), "tile label");
        String js = page("telemetry.js");
        assertTrue(js.contains("Blue: Whole machine CPU | Dashed: DevBuddy CPU"), "chart legend");
    }

    @Test
    void noPageFileOrUiSourceCallsEitherLineTheAppsCpu() throws IOException {
        for (String f : List.of("index.html", "telemetry.js", "flow.js", "repo.js", "chat.js")) {
            assertFalse(OLD_OR_WRONG.matcher(page(f)).find(), f);
        }
        for (String f : List.of("UiWorkbench.java", "TelemetryCollector.java")) {
            String src = Files.readString(Path.of("src/main/java/com/proofix/agent/ui").resolve(f), StandardCharsets.UTF_8);
            assertFalse(OLD_OR_WRONG.matcher(src).find(), f);
        }
    }
}
