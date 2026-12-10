package com.proofix.agent.setup;

import java.io.PrintStream;
import java.nio.file.Path;

/**
 * The commands besides {@code chat}: {@code init}, {@code verify-host} and {@code test}. None of them calls the model.
 */
public final class Commands {
    private Commands() {}

    public static final String USAGE = """
            usage: devbuddy ui [--port <n>] [--repo <git-url-or-path>] [--base-url <url>]
                   devbuddy init <path-to-app-repo> [--out <file>] [--force]
                   devbuddy doctor [--config devbuddy.yml]
                   devbuddy verify-host <https-url>
                   devbuddy test --config devbuddy.yml [--i-own-this-host]
                   devbuddy graph export --config devbuddy.yml --out <name>.rl [--graph <map.rl>] [--report <dir>]... [--relate <path>]
                   devbuddy chat ...   (see chat --help)""";

    static TestCommand.Env defaultEnv(Path cwd) throws com.proofix.runner.angio.AngioException {
        return new TestCommand.Env(cwd, com.proofix.runner.angio.AngioPaths.fromSystem(), com.proofix.agent.app.AppHost.REAL,
                java.time.Clock.systemDefaultZone(), com.proofix.agent.model.RetryingLlm.Sleeper.REAL, null, java.time.Duration.ofSeconds(10), null,
                new com.proofix.agent.rate.LiveSignals());
    }

    public static int run(String[] args, PrintStream out, PrintStream err) {
        Path cwd = Path.of("").toAbsolutePath();
        return switch (args[0]) {
            case "ui" -> com.proofix.agent.ui.UiCommand.run(args, out, err);
            case "init" -> InitCommand.run(args, cwd, out, err);
            case "doctor" -> {
                try {
                    yield DoctorCommand.run(args, DoctorCommand.Env.real(cwd, com.proofix.runner.angio.AngioPaths.fromSystem()), out, err);
                } catch (com.proofix.runner.angio.AngioException e) {
                    err.println("doctor: " + e.getMessage());
                    yield 1;
                }
            }
            case "verify-host" -> {
                try {
                    yield VerifyHostCommand.run(args, new com.proofix.runner.angio.RemoteHostCheck(
                            com.proofix.runner.angio.AngioPaths.fromSystem().hosts()), out, err);
                } catch (com.proofix.runner.angio.AngioException e) {
                    err.println("verify-host: " + e.getMessage());
                    yield 1;
                }
            }
            case "test" -> {
                try {
                    yield TestCommand.run(args, defaultEnv(cwd), out, err);
                } catch (com.proofix.runner.angio.AngioException e) {
                    err.println("test: " + e.getMessage());
                    yield 1;
                }
            }
            case "graph" -> {
                try {
                    Path root = com.proofix.runner.angio.AngioPaths.fromSystem().root();
                    yield com.proofix.agent.relate.GraphExportCommand.run(args, new com.proofix.agent.relate.GraphExportCommand.Env(cwd, root,
                            given -> {
                                Path exe = com.proofix.agent.relate.RelateCli.find(given, System::getenv);
                                return exe == null ? null : com.proofix.agent.relate.RelateCli.real(exe);
                            }), out, err);
                } catch (com.proofix.runner.angio.AngioException e) {
                    err.println("graph: " + e.getMessage());
                    yield 1;
                }
            }
            default -> {
                err.println("devbuddy: unknown command " + args[0]);
                err.println(USAGE);
                yield 2;
            }
        };
    }
}
