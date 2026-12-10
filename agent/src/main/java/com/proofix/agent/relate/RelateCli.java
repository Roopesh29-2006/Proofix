package com.proofix.agent.relate;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.function.UnaryOperator;

/**
 * The {@code relate} command-line tool, run without a shell (an argument list). The export script
 * goes in on standard input of {@code relate query -d <store>}; nothing DevBuddy holds is passed
 * on the command line but the store's path and fixed queries.
 */
public interface RelateCli {

    /** Runs the script into a new store. */
    void load(Path script, Path store) throws IOException;

    /** The number of nodes and of relationships in the store. */
    long[] count(Path store) throws IOException;

    String NODES = "MATCH (n) RETURN count(n) AS c";
    String RELATIONSHIPS = "MATCH ()-[r]->() RETURN count(r) AS c";
    long TIMEOUT_MINUTES = 10;

    /**
     * The tool: {@code --relate}, else {@code relate} on the PATH, else the per-user install folder
     * on Windows ({@code %LOCALAPPDATA%\Programs\relate}). Null when none is found.
     */
    static Path find(String given, UnaryOperator<String> env) {
        if (given != null) return Files.isRegularFile(Path.of(given)) ? Path.of(given) : null;
        boolean windows = System.getProperty("os.name", "").toLowerCase(java.util.Locale.ROOT).startsWith("windows");
        String exe = windows ? "relate.exe" : "relate";
        String path = env.apply("PATH");
        if (path != null) {
            for (String dir : path.split(java.io.File.pathSeparator)) {
                if (dir.isBlank()) continue;
                try {
                    Path p = Path.of(dir.strip()).resolve(exe);
                    if (Files.isRegularFile(p)) return p;
                } catch (java.nio.file.InvalidPathException e) {
                    // not a folder name; skip it
                }
            }
        }
        String local = env.apply("LOCALAPPDATA");
        if (windows && local != null) {
            Path p = Path.of(local, "Programs", "relate", exe);
            if (Files.isRegularFile(p)) return p;
        }
        return null;
    }

    static RelateCli real(Path exe) {
        return new RelateCli() {
            @Override
            public void load(Path script, Path store) throws IOException {
                ProcessBuilder pb = new ProcessBuilder(List.of(exe.toString(), "query", "-d", store.toString()));
                pb.redirectInput(script.toFile());
                pb.redirectErrorStream(true);
                Process p = pb.start();
                Deque<String> tail = drain(p.getInputStream());
                int code = waitFor(p);
                if (code != 0) {
                    throw new IOException("relate stopped with exit code " + code + (tail.isEmpty() ? "" : ": " + String.join(" | ", tail)));
                }
            }

            @Override
            public long[] count(Path store) throws IOException {
                return new long[] {one(store, NODES), one(store, RELATIONSHIPS)};
            }

            private long one(Path store, String query) throws IOException {
                ProcessBuilder pb = new ProcessBuilder(List.of(exe.toString(), "--json", "-d", store.toString(), query));
                pb.redirectError(ProcessBuilder.Redirect.DISCARD);
                Process p = pb.start();
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                try (InputStream in = p.getInputStream()) {
                    in.transferTo(out);
                }
                int code = waitFor(p);
                if (code != 0) throw new IOException("relate could not read the new store (exit code " + code + ")");
                Map<?, ?> json = new ObjectMapper().readValue(out.toString(StandardCharsets.UTF_8), Map.class);
                if (json.get("data") instanceof List<?> rows && !rows.isEmpty() && rows.get(0) instanceof Map<?, ?> row
                        && row.get("c") instanceof Number n) {
                    return n.longValue();
                }
                throw new IOException("relate gave no count for the new store");
            }
        };
    }

    /** Reads the process output to its end, keeping the last few non-timing lines (for an error message). */
    private static Deque<String> drain(InputStream in) throws IOException {
        Deque<String> tail = new ArrayDeque<>();
        try (var r = new java.io.BufferedReader(new java.io.InputStreamReader(in, StandardCharsets.UTF_8))) {
            String line;
            while ((line = r.readLine()) != null) {
                String t = line.strip();
                if (t.isEmpty() || t.startsWith("{\"elapsed_ms\"") || t.equals("timings:") || t.equals("planCache:")
                        || t.equals("miss") || t.equals("hit")) {
                    continue;
                }
                tail.addLast(t.length() > 200 ? t.substring(0, 200) : t);
                if (tail.size() > 3) tail.removeFirst();
            }
        }
        return tail;
    }

    private static int waitFor(Process p) throws IOException {
        try {
            if (!p.waitFor(TIMEOUT_MINUTES, TimeUnit.MINUTES)) {
                p.destroyForcibly();
                throw new IOException("relate did not finish in " + TIMEOUT_MINUTES + " minutes");
            }
            return p.exitValue();
        } catch (InterruptedException e) {
            p.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("interrupted");
        }
    }
}
