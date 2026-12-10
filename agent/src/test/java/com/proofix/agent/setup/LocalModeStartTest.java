package com.proofix.agent.setup;

import com.proofix.agent.ChatOptions;
import com.proofix.agent.app.AppController;
import com.proofix.agent.app.CommandWords;
import com.proofix.agent.app.RealAppLauncher;
import com.proofix.agent.model.RetryingLlm;
import com.proofix.runner.angio.AngioPaths;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayOutputStream;
import java.io.PrintStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code devbuddy chat --config devbuddy.yml} with {@code target.mode: local} still starts the app on this
 * machine: the same expand, parse and start steps the chat runs, with a real process.
 */
class LocalModeStartTest {

    @TempDir
    Path dir;

    @Test
    void localModeFromDevbuddyYmlStillStartsTheApp() throws Exception {
        int port;
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            port = s.getLocalPort();
        }
        String java = Path.of(System.getProperty("java.home"), "bin", "java").toString();
        String classes = Path.of(TinyLocalApp.class.getProtectionDomain().getCodeSource().getLocation().toURI()).toString();
        Files.createDirectories(dir.resolve("app"));
        Files.writeString(dir.resolve("devbuddy.yml"), "target: {mode: local, appDir: app, port: " + port + "}\n"
                + "start: {command: '\"" + java + "\" -cp \"" + classes + "\" " + TinyLocalApp.class.getName() + " " + port
                + "', jfr: false}\n"
                + "ready: {healthUrl: /health, timeoutSeconds: 60}\n");

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ConfigChat.Expanded x = ConfigChat.expand(new String[]{"chat", "--config", "devbuddy.yml", "--graph", "g.rl"}, dir,
                new AngioPaths(dir.resolve("data")), k -> null, new PrintStream(out));
        ChatOptions o = ChatOptions.parse(x.args(), k -> "key");
        List<String> words = CommandWords.split(o.app().command());

        AppController app = new AppController(new AppController.Config(words,
                o.baseUrl().replaceAll("/+$", "") + o.app().readyPath(), o.app().readyLog(),
                Duration.ofSeconds(o.app().readyTimeoutS()), dir.resolve("app.log"), o.app().need2xx()),
                System.getenv(), new RealAppLauncher(), Clock.systemUTC(), RetryingLlm.Sleeper.REAL, new PrintStream(out));
        try {
            AppController.Started started = app.start(AppController.Start.PLAIN);
            assertTrue(started.ready(), "local mode started the app: " + started.why() + "\n" + out);
            assertTrue(app.running());
        } finally {
            app.shutdown();
        }
    }
}
