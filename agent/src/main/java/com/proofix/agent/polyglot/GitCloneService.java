package com.proofix.agent.polyglot;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.stream.Stream;

/**
 * Thread-safe real-time Git repository cloning and local directory opening service.
 *
 * <p>On Windows, if default {@code git clone} fails with an schannel / SSL untrusted root error,
 * automatically retries with {@code git -c http.sslBackend=openssl clone}. Never disables SSL verification.
 */
public final class GitCloneService {

    private static final boolean IS_WINDOWS = System.getProperty("os.name", "")
            .toLowerCase(Locale.ROOT).contains("win");
    private static final Duration CLONE_TIMEOUT = Duration.ofMinutes(4);

    public record CloneResult(
            Path localPath,
            String source,
            boolean cloned,
            boolean usedOpenSslFallback,
            String branch,
            String commitSha,
            long durationMs) {}

    private final Path clonesRoot;

    public GitCloneService(Path clonesRoot) {
        this.clonesRoot = clonesRoot.toAbsolutePath().normalize();
    }

    public Path clonesRoot() {
        return clonesRoot;
    }

    /** Told when a URL in the page's clone box has a user name or token in it. Never repeats the URL. */
    public static final String CREDENTIALS_IN_URL = "This URL has a user name or token in it. Remove it and paste the plain "
            + "https:// URL; for a private repository, sign in once with Git Credential Manager "
            + "(it comes with Git for Windows) and DevBuddy's clone uses that sign-in.";

    /**
     * The check for the page's clone box: only a plain {@code https://} URL with a host and no user name or
     * token. Anything else (http, ssh, git, file, {@code user@host:path}, a local folder, a value starting with
     * {@code -}) is refused with an {@link IllegalArgumentException} whose message never repeats the value.
     *
     * @return the URL, stripped
     */
    public static String requireHttpsUrl(String raw) {
        if (raw == null || raw.isBlank()) throw new IllegalArgumentException("Paste an https:// Git URL.");
        String s = raw.strip();
        if (s.startsWith("-")) throw new IllegalArgumentException("A repository URL cannot start with \"-\".");
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (Character.isWhitespace(c) || Character.isISOControl(c)) {
                throw new IllegalArgumentException("A repository URL cannot contain spaces or control characters.");
            }
        }
        if (!s.regionMatches(true, 0, "https://", 0, 8)) {
            throw new IllegalArgumentException("Only https:// Git URLs can be cloned here (http, ssh, git, file, "
                    + "user@host:path and local folders are not accepted).");
        }
        java.net.URI uri;
        try {
            uri = new java.net.URI(s);
        } catch (java.net.URISyntaxException e) {
            throw new IllegalArgumentException("That is not a valid https:// URL.");
        }
        if (uri.getRawUserInfo() != null || s.substring(8).split("[/?#]", 2)[0].contains("@")) {
            throw new IllegalArgumentException(CREDENTIALS_IN_URL);
        }
        if (uri.getHost() == null || uri.getHost().isBlank()) {
            throw new IllegalArgumentException("That https:// URL has no host name.");
        }
        return s;
    }

    /**
     * The git command for one clone: {@code --} ends git's options, so the URL and folder are never read as one.
     */
    static List<String> cloneCommand(String url, Path targetDir, boolean openSsl) {
        List<String> cmd = new ArrayList<>();
        cmd.add("git");
        if (openSsl) {
            cmd.add("-c");
            cmd.add("http.sslBackend=openssl");
        }
        cmd.addAll(List.of("clone", "--depth", "1", "--progress", "--", url, targetDir.toString()));
        return List.copyOf(cmd);
    }

    /** The page's clone box: clones a plain https:// URL ({@link #requireHttpsUrl}) into the clones folder. */
    public CloneResult cloneHttps(String rawUrl, Consumer<String> progressListener) throws IOException {
        String url = requireHttpsUrl(rawUrl);
        return cloneInto(url, progressListener, System.nanoTime());
    }

    /**
     * For the terminal's {@code devbuddy ui --repo} only (the person typed it on their own machine): clones a Git
     * URL into the managed clones directory, or opens an existing local directory directly. The page never calls
     * this; its clone box uses {@link #cloneHttps}.
     */
    public CloneResult cloneOrOpen(String rawSource, Consumer<String> progressListener) throws IOException {
        if (rawSource == null || rawSource.isBlank()) {
            throw new IOException("Repository URL or local directory path is required.");
        }
        String source = rawSource.trim();
        long t0 = System.nanoTime();

        if (!isGitUrl(source)) {
            Path local = Path.of(source).toAbsolutePath().normalize();
            if (!Files.isDirectory(local)) {
                throw new IOException("Local directory does not exist: " + local);
            }
            emit(progressListener, "Opened local repository: " + local);
            String sha = readGitInfo(local, "rev-parse", "--short", "HEAD");
            String branch = readGitInfo(local, "rev-parse", "--abbrev-ref", "HEAD");
            return new CloneResult(local, source, false, false, branch, sha, elapsedMs(t0));
        }

        return cloneInto(source, progressListener, t0);
    }

    private CloneResult cloneInto(String source, Consumer<String> progressListener, long t0) throws IOException {
        Files.createDirectories(clonesRoot);
        String slug = slugFromUrl(source);
        String hash = shortHash(source + "-" + System.currentTimeMillis());
        Path targetDir = clonesRoot.resolve(slug + "-" + hash);

        emit(progressListener, "Cloning " + source + " ...");
        List<String> primaryCmd = cloneCommand(source, targetDir, false);
        ExecResult first = runGitClone(primaryCmd, progressListener);

        if (first.exitCode == 0) {
            emit(progressListener, "Clone complete: " + targetDir.getFileName());
            String sha = readGitInfo(targetDir, "rev-parse", "--short", "HEAD");
            String branch = readGitInfo(targetDir, "rev-parse", "--abbrev-ref", "HEAD");
            return new CloneResult(targetDir, source, true, false, branch, sha, elapsedMs(t0));
        }

        if (IS_WINDOWS && isSchannelSslFailure(first.output)) {
            emit(progressListener, "Windows schannel SSL check failed; retrying with OpenSSL backend (SSL verification stays enabled)...");
            deleteQuietly(targetDir);
            List<String> retryCmd = cloneCommand(source, targetDir, true);
            ExecResult second = runGitClone(retryCmd, progressListener);
            if (second.exitCode == 0) {
                emit(progressListener, "Clone complete via OpenSSL backend: " + targetDir.getFileName());
                String sha = readGitInfo(targetDir, "rev-parse", "--short", "HEAD");
                String branch = readGitInfo(targetDir, "rev-parse", "--abbrev-ref", "HEAD");
                return new CloneResult(targetDir, source, true, true, branch, sha, elapsedMs(t0));
            }
            deleteQuietly(targetDir);
            throw new IOException("Git clone failed even with OpenSSL backend (exit " + second.exitCode + "): "
                    + summarizeError(second.output));
        }

        deleteQuietly(targetDir);
        throw new IOException("Git clone failed (exit " + first.exitCode + "): " + summarizeError(first.output));
    }

    public static boolean isGitUrl(String source) {
        if (source == null) return false;
        String s = source.trim();
        String lower = s.toLowerCase(Locale.ROOT);
        if (lower.startsWith("https://") || lower.startsWith("http://")
                || lower.startsWith("ssh://") || lower.startsWith("git://")
                || lower.startsWith("file://")) {
            return true;
        }
        // SCP-like SSH syntax: git@github.com:org/repo.git
        return s.matches("^[a-zA-Z0-9._-]+@[a-zA-Z0-9.-]+:.+$");
    }

    public static boolean isSchannelSslFailure(String output) {
        if (output == null || output.isBlank()) return false;
        String lower = output.toLowerCase(Locale.ROOT);
        return lower.contains("schannel")
                || lower.contains("sec_e_untrusted_root")
                || lower.contains("crypt_e_no_revocation_check")
                || lower.contains("crypt_e_revocation_offline")
                || lower.contains("ssl certificate problem")
                || lower.contains("unable to get local issuer certificate")
                || lower.contains("initializesecuritycontext");
    }

    public static String slugFromUrl(String url) {
        String s = url.trim();
        while (s.endsWith("/")) s = s.substring(0, s.length() - 1);
        if (s.endsWith(".git")) s = s.substring(0, s.length() - 4);
        int slash = Math.max(s.lastIndexOf('/'), s.lastIndexOf(':'));
        String tail = slash >= 0 && slash + 1 < s.length() ? s.substring(slash + 1) : "repo";
        String clean = tail.replaceAll("[^a-zA-Z0-9._-]", "-");
        if (clean.isBlank() || clean.equals(".") || clean.equals("..")) return "repo";
        return clean.length() > 40 ? clean.substring(0, 40) : clean;
    }

    private record ExecResult(int exitCode, String output) {}

    private static ExecResult runGitClone(List<String> command, Consumer<String> progressListener) throws IOException {
        ProcessBuilder pb = new ProcessBuilder(command);
        pb.redirectErrorStream(true);
        pb.environment().put("GIT_TERMINAL_PROMPT", "0");
        Process proc = pb.start();

        StringBuilder allOutput = new StringBuilder();
        Thread reader = Thread.ofVirtual().name("git-clone-reader").start(() -> {
            try (InputStream in = proc.getInputStream()) {
                StringBuilder line = new StringBuilder();
                byte[] buf = new byte[1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    String chunk = new String(buf, 0, n, StandardCharsets.UTF_8);
                    for (int i = 0; i < chunk.length(); i++) {
                        char c = chunk.charAt(i);
                        if (c == '\r' || c == '\n') {
                            String text = line.toString().trim();
                            if (!text.isEmpty()) {
                                allOutput.append(text).append('\n');
                                emit(progressListener, text);
                            }
                            line.setLength(0);
                        } else {
                            line.append(c);
                        }
                    }
                }
                String tail = line.toString().trim();
                if (!tail.isEmpty()) {
                    allOutput.append(tail).append('\n');
                    emit(progressListener, tail);
                }
            } catch (IOException ignored) {
                // process closed
            }
        });

        try {
            boolean finished = proc.waitFor(CLONE_TIMEOUT.toSeconds(), TimeUnit.SECONDS);
            if (!finished) {
                proc.destroyForcibly();
                reader.join(2000);
                return new ExecResult(-1, allOutput + "\nTimed out after " + CLONE_TIMEOUT.toMinutes() + " minutes.");
            }
            reader.join(2000);
            return new ExecResult(proc.exitValue(), allOutput.toString());
        } catch (InterruptedException e) {
            proc.destroyForcibly();
            Thread.currentThread().interrupt();
            throw new IOException("Git clone interrupted", e);
        }
    }

    private static String readGitInfo(Path repoDir, String... gitArgs) {
        try {
            List<String> cmd = new ArrayList<>();
            cmd.add("git");
            cmd.addAll(List.of(gitArgs));
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.directory(repoDir.toFile());
            pb.redirectErrorStream(true);
            Process p = pb.start();
            byte[] bytes = p.getInputStream().readAllBytes();
            boolean ok = p.waitFor(5, TimeUnit.SECONDS) && p.exitValue() == 0;
            return ok ? new String(bytes, StandardCharsets.UTF_8).trim() : "";
        } catch (IOException | InterruptedException e) {
            if (e instanceof InterruptedException) Thread.currentThread().interrupt();
            return "";
        }
    }

    private static void deleteQuietly(Path dir) {
        if (dir == null || !Files.exists(dir)) return;
        try (Stream<Path> walk = Files.walk(dir)) {
            walk.sorted(Comparator.reverseOrder()).forEach(p -> {
                try {
                    Files.deleteIfExists(p);
                } catch (IOException ignored) {
                    // best effort cleanup
                }
            });
        } catch (IOException ignored) {
            // best effort cleanup
        }
    }

    private static String shortHash(String input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(input.getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest, 0, 4);
        } catch (NoSuchAlgorithmException e) {
            return Integer.toHexString(input.hashCode());
        }
    }

    private static String summarizeError(String output) {
        if (output == null || output.isBlank()) return "unknown git error";
        String[] lines = output.strip().split("\\R");
        for (int i = lines.length - 1; i >= 0; i--) {
            String l = lines[i].trim();
            if (!l.isEmpty()) return l.length() > 240 ? l.substring(0, 240) : l;
        }
        return "unknown git error";
    }

    private static void emit(Consumer<String> listener, String line) {
        if (listener == null || line == null || line.isBlank()) return;
        try {
            listener.accept(line);
        } catch (RuntimeException ignored) {
            // never let listener break cloning
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000L;
    }
}
