package com.proofix.agent.ui;

import com.fasterxml.jackson.databind.JsonNode;
import com.proofix.agent.approval.Approver;
import com.proofix.agent.polyglot.PolyglotRepoService;
import com.proofix.agent.proof.PrProofCard;
import com.proofix.agent.settings.ExperimentKnobs;
import com.proofix.runner.angio.AngioException;
import com.proofix.runner.angio.LoopbackGuard;
import com.proofix.runner.polyglot.PolyglotEndpoint;
import com.proofix.runner.polyglot.RepoAnalysis;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Thread-safe bridge between the DevBuddy Web UI and:
 * <ul>
 *   <li>{@link PolyglotRepoService}: real-time Git cloning, multi-language detection, app lifecycle, and Quick Check;</li>
 *   <li>{@link TelemetryCollector}: live 1-second system + load telemetry and transparent calculations;</li>
 *   <li>{@link PrProofCard} &amp; {@link ExperimentKnobs}: PR Proof Card Markdown/SVG generation and knob catalog.</li>
 * </ul>
 */
public final class UiWorkbench implements AutoCloseable {

    private final Events events;
    private final TelemetryCollector telemetry;
    private final PolyglotRepoService repoService;
    private final Approver approver;
    private final ExecutorService runner;
    private final AtomicBoolean checkRunning = new AtomicBoolean(false);

    private volatile PolyglotRepoService.RepoHandle currentHandle;
    private volatile RepoAnalysis currentAnalysis;
    private volatile PolyglotRepoService.QuickCheckResult baselineCheck;
    private volatile PolyglotRepoService.QuickCheckResult latestCheck;
    private volatile List<Map<String, Object>> latestSweepRows = List.of();
    private volatile Map<String, Object> lastProofEvent;
    private volatile PrProofCard.Card latestCard;
    private volatile int lastTargetP95Ms = 1000;

    /** No approver: anything that needs a yes (write probes) is refused. */
    public UiWorkbench(Events events, TelemetryCollector telemetry) {
        this(events, telemetry, new PolyglotRepoService(), ask -> false);
    }

    public UiWorkbench(Events events, TelemetryCollector telemetry, Approver approver) {
        this(events, telemetry, new PolyglotRepoService(), approver);
    }

    public UiWorkbench(Events events, TelemetryCollector telemetry, PolyglotRepoService repoService, Approver approver) {
        this.events = events;
        this.telemetry = telemetry;
        this.repoService = repoService;
        this.approver = approver == null ? ask -> false : approver;
        this.runner = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "devbuddy-workbench");
            t.setDaemon(true);
            return t;
        });
        if (events != null) {
            events.watch((type, ev) -> {
                if ("proof".equals(type)) {
                    lastProofEvent = ev;
                } else if (("config".equals(type) || "target".equals(type)) && ev.get("targetP95Ms") instanceof Number n) {
                    lastTargetP95Ms = n.intValue();
                }
            });
        }
    }

    public Map<String, Object> state() {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("handle", currentHandle);
        out.put("analysis", currentAnalysis);
        out.put("runningApp", repoService.activeApp().orElse(null));
        out.put("checkRunning", checkRunning.get());
        out.put("hasCheck", latestCheck != null);
        out.put("hasProof", lastProofEvent != null);
        out.put("knobs", ExperimentKnobs.catalogJson());
        return out;
    }

    /**
     * The page's clone box: clones a plain https:// URL only, then runs universal multi-language analysis.
     * Anything else (http, ssh, git, file, user@host:path, a local folder, a user name or token in the URL) is
     * refused with an {@link IllegalArgumentException} before anything is shown or run.
     */
    public Map<String, Object> cloneAndAnalyze(String source) throws IOException {
        String url = com.proofix.agent.polyglot.GitCloneService.requireHttpsUrl(source);
        emitProgress("Cloning " + url + "...");
        return analyze(repoService.cloneHttpsRepo(url, this::emitProgress));
    }

    /**
     * The terminal's {@code devbuddy ui --repo} only: a Git URL or a local folder, as typed by the person on their
     * own machine. The page never calls this.
     */
    public Map<String, Object> openFromTerminal(String source) throws IOException {
        if (source == null || source.isBlank()) {
            throw new IllegalArgumentException("Provide a Git URL or local repository path.");
        }
        String trimmed = source.strip();
        emitProgress("Cloning / opening " + trimmed + "...");
        return analyze(repoService.cloneOrOpenRepo(trimmed, this::emitProgress));
    }

    private Map<String, Object> analyze(PolyglotRepoService.RepoHandle handle) throws IOException {
        currentHandle = handle;
        emitProgress("Analyzing stack, runtime, and endpoints in " + handle.name() + "...");
        RepoAnalysis analysis = repoService.analyzeRepo(handle.localPath());
        currentAnalysis = analysis;
        baselineCheck = null;
        latestCheck = null;
        latestSweepRows = List.of();
        if (events != null) {
            events.emit("repo_analysis", Map.of("handle", handle, "analysis", analysis));
            events.emit("notice", Map.of("text", (handle.cloned() ? "Cloned " : "Opened ") + analysis.repoName()
                    + " [" + analysis.primaryLanguage() + " / " + analysis.primaryFramework() + ", "
                    + analysis.endpoints().size() + " endpoints detected]."));
            emitInitialAnalysisFlow(analysis);
        }
        Map<String, Object> res = new LinkedHashMap<>();
        res.put("ok", true);
        res.put("handle", handle);
        res.put("analysis", analysis);
        return res;
    }

    /** Starts the detected app (or custom command) or attaches to an already-running URL. */
    public Map<String, Object> startOrAttach(boolean attachOnly, String command, String baseUrl, String healthPath) {
        String resolvedHealth = (healthPath != null && !healthPath.isBlank()) ? healthPath.strip()
                : (currentAnalysis != null && currentAnalysis.healthPath() != null ? currentAnalysis.healthPath() : "/");
        String resolvedUrl = (baseUrl != null && !baseUrl.isBlank()) ? baseUrl.strip()
                : (currentAnalysis != null && currentAnalysis.suggestedBaseUrl() != null
                ? currentAnalysis.suggestedBaseUrl() : "http://127.0.0.1:8080");

        PolyglotRepoService.RunningApp app;
        if (attachOnly) {
            app = repoService.attachApp(resolvedUrl, resolvedHealth);
        } else {
            PolyglotRepoService.StartAppRequest req;
            Path repoPath = currentHandle != null ? currentHandle.localPath()
                    : (currentAnalysis != null ? currentAnalysis.repoPath() : Path.of("").toAbsolutePath());
            if (command != null && !command.isBlank()) {
                req = PolyglotRepoService.StartAppRequest.custom(repoPath, command.strip(), resolvedUrl, resolvedHealth);
            } else if (currentAnalysis != null) {
                req = PolyglotRepoService.StartAppRequest.fromAnalysis(currentAnalysis);
            } else {
                throw new IllegalArgumentException("Clone/scan a repo or enter a start command first.");
            }
            app = repoService.startApp(req, line -> emitProgress("app: " + line));
        }
        if (events != null) {
            events.emit("repo_app", Map.of("app", app));
            events.emit("notice", Map.of("text", app.message()));
        }
        return Map.of("ok", app.ready(), "app", app);
    }

    public Map<String, Object> stopApp() {
        boolean stopped = repoService.stopApp();
        if (events != null) {
            Map<String, Object> ev = new LinkedHashMap<>();
            ev.put("app", null);
            events.emit("repo_app", ev);
            if (stopped) events.emit("notice", Map.of("text", "Managed app stopped."));
        }
        return Map.of("ok", true, "stopped", stopped);
    }

    private static final java.util.regex.Pattern LOAD_INTENT = java.util.regex.Pattern.compile(
            "(?i)\\b(test|check|chek|load|benchmark|stress|run|users?|concurrent|latency|p95|rps|throughput|endpoint|selected|handle|break|capacity|scale|perf|performance|probe)\\b");
    private static final java.util.regex.Pattern ALL_ENDPOINTS_INTENT = java.util.regex.Pattern.compile(
            "(?i)\\b(all\\s+endpoints?|every\\s+endpoint|sweep|all\\s+routes?|all\\s+apis?)\\b");
    private static final java.util.regex.Pattern USER_COUNT = java.util.regex.Pattern.compile(
            "(?i)\\b(\\d{1,3})\\s*(?:virtual\\s+)?(?:users?|concurrent|vus?|threads?)\\b");

    public boolean hasClonedRepo() {
        return currentAnalysis != null;
    }

    /** Returns true whenever a polyglot repo is active so every chat message stays on the cloned repo. */
    public boolean shouldHandleChatQuestion(String question) {
        return hasClonedRepo() && question != null && !question.isBlank();
    }

    /** Builds a sensible step-up ramp up to N users if the question mentions a user count (e.g. "100 users"). */
    static List<Integer> extractRampFromQuestion(String question) {
        if (question == null) return List.of();
        java.util.regex.Matcher m = USER_COUNT.matcher(question);
        if (!m.find()) return List.of();
        int n = Integer.parseInt(m.group(1));
        if (n <= 0) return List.of();
        int cap = Math.min(n, com.proofix.runner.angio.LoadGenerator.MAX_USERS);
        if (cap <= 5) return List.of(cap);
        if (cap <= 15) return List.of(Math.max(1, cap / 2), cap);
        int s1 = Math.max(5, cap / 10);
        int s2 = Math.max(s1 + 1, cap / 4);
        int s3 = Math.max(s2 + 1, cap / 2);
        List<Integer> ramp = new ArrayList<>();
        ramp.add(s1);
        if (s2 < cap) ramp.add(s2);
        if (s3 < cap && s3 > s2) ramp.add(s3);
        ramp.add(cap);
        return ramp;
    }

    /** Routes a chat question to All-Endpoints Sweep, selected-endpoint Quick Check, or cloned-repo optimization advice. */
    public Map<String, Object> handleChatQuestion(String question, JsonNode context) {
        if (ALL_ENDPOINTS_INTENT.matcher(question).find()) {
            return startCheckAll(context, question);
        }
        if (!LOAD_INTENT.matcher(question).find()) {
            if (events != null) {
                events.emit("user", Map.of("text", question));
                events.emit("agent", Map.of("text", formatPolyglotAdvice(question)));
            }
            return Map.of("accepted", true, "mode", "advice");
        }
        if (!checkRunning.compareAndSet(false, true)) {
            return Map.of("accepted", false, "why", "A Quick Check is already running.");
        }
        String baseUrl = textOr(context, "baseUrl",
                repoService.activeApp().map(PolyglotRepoService.RunningApp::baseUrl)
                        .orElse(currentAnalysis != null ? currentAnalysis.suggestedBaseUrl() : "http://127.0.0.1:8080"));
        String defaultPath = currentAnalysis != null && currentAnalysis.healthPath() != null ? currentAnalysis.healthPath() : "/";
        String method = textOr(context, "method", "GET").toUpperCase();
        String path = textOr(context, "path", defaultPath);
        String reqBody = textOr(context, "body", null);
        int targetMs = context != null && context.path("targetP95Ms").isInt() ? context.path("targetP95Ms").asInt() : lastTargetP95Ms;
        if (targetMs >= 50 && targetMs <= 60_000) {
            lastTargetP95Ms = targetMs;
            telemetry.setTargetP95Ms(targetMs);
        }
        List<Integer> fromQuestion = extractRampFromQuestion(question);
        List<Integer> levels = !fromQuestion.isEmpty() ? fromQuestion : parseLevels(context);
        int secondsPerLevel = context != null && context.path("secondsPerLevel").isInt()
                ? Math.max(2, Math.min(30, context.path("secondsPerLevel").asInt())) : 5;

        PolyglotRepoService.QuickCheckRequest req = new PolyglotRepoService.QuickCheckRequest(
                baseUrl, method, path, reqBody, levels, secondsPerLevel);
        String pageLabel = method + " " + path;

        if (events != null) {
            events.emit("user", Map.of("text", question));
        }
        // Only a proposal: runCheckAsync asks the approver first and sends nothing without a yes.
        runner.submit(() -> runCheckAsync(req, pageLabel, targetMs, true));
        return Map.of("accepted", true, "page", pageLabel, "baseUrl", baseUrl, "levels", levels);
    }

    /** Starts an asynchronous Quick Check load test and streams live progress into TelemetryCollector. */
    public Map<String, Object> startQuickCheck(JsonNode body) {
        if (!checkRunning.compareAndSet(false, true)) {
            return Map.of("accepted", false, "why", "A Quick Check is already running.");
        }
        String baseUrl = textOr(body, "baseUrl",
                repoService.activeApp().map(PolyglotRepoService.RunningApp::baseUrl)
                        .orElse(currentAnalysis != null ? currentAnalysis.suggestedBaseUrl() : "http://127.0.0.1:8080"));
        String method = textOr(body, "method", "GET").toUpperCase();
        String path = textOr(body, "path", currentAnalysis != null && currentAnalysis.healthPath() != null ? currentAnalysis.healthPath() : "/");
        String reqBody = textOr(body, "body", null);
        int targetMs = body != null && body.path("targetP95Ms").isInt() ? body.path("targetP95Ms").asInt() : lastTargetP95Ms;
        if (targetMs >= 50 && targetMs <= 60_000) {
            lastTargetP95Ms = targetMs;
            telemetry.setTargetP95Ms(targetMs);
        }
        List<Integer> levels = parseLevels(body);
        int secondsPerLevel = body != null && body.path("secondsPerLevel").isInt()
                ? Math.max(2, Math.min(30, body.path("secondsPerLevel").asInt())) : 5;

        PolyglotRepoService.QuickCheckRequest req = new PolyglotRepoService.QuickCheckRequest(
                baseUrl, method, path, reqBody, levels, secondsPerLevel);
        String pageLabel = method + " " + path;

        runner.submit(() -> runCheckAsync(req, pageLabel, targetMs, false));
        return Map.of("accepted", true, "page", pageLabel, "baseUrl", baseUrl);
    }

    /** The approval question for write probes in a sweep: they may change the app's data. */
    record WriteProbeAsk(List<String> routes) implements Approver.Ask {
        WriteProbeAsk {
            routes = List.copyOf(routes);
        }

        @Override
        public String question() {
            int shown = Math.min(10, routes.size());
            StringBuilder s = new StringBuilder("Also send write requests (may change data) to ")
                    .append(routes.size()).append(routes.size() == 1 ? " route: " : " routes: ");
            s.append(String.join(", ", routes.subList(0, shown)));
            if (routes.size() > shown) s.append(" and ").append(routes.size() - shown).append(" more");
            return s.append(". Each gets one request with the body {}. [y/n] ").toString();
        }
    }

    /** POST, PUT, PATCH and DELETE may change data; a sweep sends them only after a yes. */
    static boolean isWriteMethod(String method) {
        return method != null && switch (method.toUpperCase(java.util.Locale.ROOT)) {
            case "POST", "PUT", "PATCH", "DELETE" -> true;
            default -> false;
        };
    }

    /**
     * Probes all discovered endpoints and load-tests top healthy GET endpoints without stopping on 401/403.
     * The base URL must be on this machine ({@link LoopbackGuard}); it is checked before anything is sent.
     * Only reads are probed unless the body has {@code allowWrites: true} AND the person says yes in the page.
     */
    public Map<String, Object> startCheckAll(JsonNode body, String chatQuestion) {
        String baseUrl = textOr(body, "baseUrl",
                repoService.activeApp().map(PolyglotRepoService.RunningApp::baseUrl)
                        .orElse(currentAnalysis != null ? currentAnalysis.suggestedBaseUrl() : "http://127.0.0.1:8080"));
        if (baseUrl.endsWith("/")) baseUrl = baseUrl.substring(0, baseUrl.length() - 1);
        try {
            LoopbackGuard.check(baseUrl);
        } catch (AngioException e) {
            return Map.of("accepted", false, "refused", true, "why", e.getMessage());
        }
        boolean allowWrites = body != null && body.path("allowWrites").asBoolean(false);
        if (!checkRunning.compareAndSet(false, true)) {
            return Map.of("accepted", false, "why", "A check is already running.");
        }
        int targetMs = body != null && body.path("targetP95Ms").isInt() ? body.path("targetP95Ms").asInt() : lastTargetP95Ms;
        if (targetMs >= 50 && targetMs <= 60_000) {
            lastTargetP95Ms = targetMs;
            telemetry.setTargetP95Ms(targetMs);
        }
        List<PolyglotEndpoint> endpoints = (currentAnalysis != null && !currentAnalysis.endpoints().isEmpty())
                ? currentAnalysis.endpoints()
                : List.of(new PolyglotEndpoint("GET", "/", "", 0, "generic", ""));
        List<Integer> levels = parseLevels(body);

        boolean fromChat = chatQuestion != null && !chatQuestion.isBlank();
        if (fromChat && events != null) {
            events.emit("user", Map.of("text", chatQuestion));
        }
        if (!fromChat) emitSweepStart(endpoints.size(), baseUrl, targetMs); // a button click is the yes
        String finalBaseUrl = baseUrl;
        // From the chat this is only a proposal: runCheckAllAsync asks the approver first.
        runner.submit(() -> runCheckAllAsync(finalBaseUrl, endpoints, targetMs, levels, fromChat, allowWrites));
        return Map.of("accepted", true, "total", endpoints.size(), "baseUrl", baseUrl);
    }

    /** The approval question for a sweep asked for in the chat: probes plus a short load test. */
    record SweepAsk(String baseUrl, int routes, int users) implements Approver.Ask {
        @Override
        public String question() {
            return "Run an all-endpoints sweep at " + baseUrl + ": one GET to each of " + routes
                    + (routes == 1 ? " route" : " routes") + ", then load-test up to " + SWEEP_LOAD_ROUTES
                    + " healthy GET routes at " + users + (users == 1 ? " user" : " users") + " for "
                    + SWEEP_LOAD_SECONDS + " s each? [y/n] ";
        }
    }

    static final int SWEEP_LOAD_ROUTES = 6;
    static final int SWEEP_LOAD_SECONDS = 2;

    private static int sweepLoadUsers(List<Integer> levels) {
        return levels.isEmpty() ? 10 : Math.min(50, levels.get(0));
    }

    private void emitSweepStart(int total, String baseUrl, int targetMs) {
        if (events == null) return;
        events.emit("busy", Map.of("busy", true, "text", "Sweeping " + total + " endpoints..."));
        events.emit("notice", Map.of("text", "Starting All-Endpoints Sweep across " + total + " endpoints..."));
        events.emit("sweep_start", Map.of("total", total, "baseUrl", baseUrl, "targetP95Ms", targetMs));
    }

    private void runCheckAllAsync(String baseUrl, List<PolyglotEndpoint> endpoints, int targetMs,
                                  List<Integer> levels, boolean fromChat, boolean allowWrites) {
        List<Map<String, Object>> rows = new ArrayList<>();
        try {
            if (fromChat) {
                boolean yes;
                try {
                    yes = approver.approve(new SweepAsk(baseUrl, endpoints.size(), sweepLoadUsers(levels)));
                } catch (RuntimeException e) {
                    yes = false;
                }
                if (!yes) {
                    if (events != null) {
                        events.emit("agent", Map.of("text", "Not run: no endpoint sweep at " + baseUrl + " without your yes."));
                    }
                    return;
                }
                emitSweepStart(endpoints.size(), baseUrl, targetMs);
            }
            telemetry.resetLoadTest("ALL (" + endpoints.size() + " endpoints)");
            List<String> writeRoutes = new ArrayList<>();
            for (PolyglotEndpoint ep : endpoints) {
                if (isWriteMethod(ep.method())) writeRoutes.add(ep.method() + " " + ep.path());
            }
            boolean sendWrites = false;
            if (allowWrites && !writeRoutes.isEmpty()) {
                sendWrites = approver.approve(new WriteProbeAsk(writeRoutes));
                if (events != null) {
                    events.emit("notice", Map.of("text", sendWrites
                            ? "Write requests approved: " + writeRoutes.size() + " write routes get one request each."
                            : "Write requests not sent: " + writeRoutes.size() + " write routes skipped."));
                }
            }
            HttpClient client = HttpClient.newBuilder()
                    .connectTimeout(Duration.ofSeconds(3))
                    .followRedirects(HttpClient.Redirect.NEVER)
                    .proxy(HttpClient.Builder.NO_PROXY)
                    .build();
            int total = endpoints.size();
            for (int i = 0; i < total; i++) {
                PolyglotEndpoint ep = endpoints.get(i);
                String method = ep.method();
                String path = PolyglotRepoService.sanitizePathParams(ep.path());
                String endpointLabel = method + " " + path;
                int httpCode = 0;
                double probeMs = 0.0;
                String status;
                if (isWriteMethod(method) && !sendWrites) {
                    Map<String, Object> skipped = new LinkedHashMap<>();
                    skipped.put("endpoint", endpointLabel);
                    skipped.put("method", method);
                    skipped.put("path", path);
                    skipped.put("status", "SKIPPED");
                    skipped.put("httpCode", 0);
                    skipped.put("probeMs", 0.0);
                    skipped.put("p95Ms", 0.0);
                    skipped.put("rps", 0.0);
                    skipped.put("errorRatePct", 0.0);
                    skipped.put("loadTested", false);
                    rows.add(skipped);
                    if (events != null) {
                        events.emit("sweep_progress", Map.of(
                                "done", i + 1, "total", total, "phase", "probing", "row", new LinkedHashMap<>(skipped)));
                    }
                    continue;
                }
                try {
                    HttpRequest.Builder rb = HttpRequest.newBuilder(URI.create(baseUrl + path))
                            .timeout(Duration.ofSeconds(3));
                    if ("POST".equals(method) || "PUT".equals(method) || "PATCH".equals(method)) {
                        rb.header("Content-Type", "application/json")
                                .method(method, HttpRequest.BodyPublishers.ofString("{}"));
                    } else if ("GET".equals(method) || "DELETE".equals(method) || "HEAD".equals(method)) {
                        rb.method(method, HttpRequest.BodyPublishers.noBody());
                    } else {
                        rb.method("GET", HttpRequest.BodyPublishers.noBody());
                    }
                    long t0 = System.nanoTime();
                    HttpResponse<Void> resp = client.send(rb.build(), HttpResponse.BodyHandlers.discarding());
                    probeMs = Math.round(((System.nanoTime() - t0) / 1_000_000.0) * 10.0) / 10.0;
                    httpCode = resp.statusCode();
                    if (httpCode >= 200 && httpCode < 400) {
                        status = probeMs > targetMs ? "DEGRADED" : "PASS";
                    } else if (httpCode == 400 || httpCode == 422) {
                        status = "SCHEMA";
                    } else if (httpCode == 401 || httpCode == 403) {
                        status = "AUTH";
                    } else if (httpCode == 404 || httpCode == 405) {
                        status = "NOT_FOUND";
                    } else {
                        status = "ERROR";
                    }
                } catch (IOException | InterruptedException | RuntimeException ex) {
                    if (ex instanceof InterruptedException) Thread.currentThread().interrupt();
                    status = "ERROR";
                }

                Map<String, Object> row = new LinkedHashMap<>();
                row.put("endpoint", endpointLabel);
                row.put("method", method);
                row.put("path", path);
                row.put("status", status);
                row.put("httpCode", httpCode);
                row.put("probeMs", probeMs);
                row.put("p95Ms", probeMs);
                row.put("rps", 0.0);
                row.put("errorRatePct", (httpCode >= 200 && httpCode < 400) || httpCode == 400 || httpCode == 422 || httpCode == 401 || httpCode == 403 ? 0.0 : 100.0);
                row.put("loadTested", false);
                rows.add(row);

                telemetry.updateLiveLoad(endpointLabel, 1, 0.0, probeMs, null, probeMs, null,
                        (double) row.get("errorRatePct"), i + 1L, "ERROR".equals(status) ? 1L : 0L, "probing");
                if (events != null) {
                    events.emit("sweep_progress", Map.of(
                            "done", i + 1, "total", total, "phase", "probing", "row", new LinkedHashMap<>(row)));
                }
            }

            List<Map<String, Object>> candidates = new ArrayList<>();
            for (Map<String, Object> r : rows) {
                int code = ((Number) r.get("httpCode")).intValue();
                if (code >= 200 && code < 400 && "GET".equals(r.get("method"))) {
                    candidates.add(r);
                }
            }
            candidates.sort((a, b) -> Double.compare(((Number) b.get("probeMs")).doubleValue(), ((Number) a.get("probeMs")).doubleValue()));
            int loadLimit = Math.min(SWEEP_LOAD_ROUTES, candidates.size());
            int loadUsers = sweepLoadUsers(levels);

            for (int i = 0; i < loadLimit; i++) {
                Map<String, Object> row = candidates.get(i);
                String epLabel = (String) row.get("endpoint");
                String method = (String) row.get("method");
                String path = (String) row.get("path");
                try {
                    PolyglotRepoService.QuickCheckRequest qReq = new PolyglotRepoService.QuickCheckRequest(
                            baseUrl, method, path, null, List.of(loadUsers), SWEEP_LOAD_SECONDS);
                    PolyglotRepoService.QuickCheckResult res = repoService.runQuickCheck(qReq, prog -> {
                        double errPct = prog.requests() > 0 ? (prog.errors() * 100.0) / prog.requests() : 0.0;
                        telemetry.updateLiveLoad(epLabel, prog.users(), prog.rps(), prog.avgMs(),
                                null, prog.p95Ms(), null, // progress measures avg and p95 only
                                errPct, prog.requests(), prog.errors(), "loading");
                    });
                    double p95 = res.peakP95Ms();
                    double rps = res.peakRps();
                    double errPct = res.totalRequests() > 0 ? Math.round((res.totalErrors() * 1000.0) / res.totalRequests()) / 10.0 : 0.0;
                    String newStatus = (p95 > targetMs || errPct >= 1.0) ? "DEGRADED" : "PASS";
                    row.put("p95Ms", Math.round(p95 * 10.0) / 10.0);
                    row.put("rps", Math.round(rps * 10.0) / 10.0);
                    row.put("errorRatePct", errPct);
                    row.put("loadTested", true);
                    row.put("status", newStatus);
                    emitSweepFanoutFlow(baseUrl, rows, loadUsers, targetMs);
                } catch (AngioException | RuntimeException ignored) {
                    row.put("status", "ERROR");
                }
                if (events != null) {
                    events.emit("sweep_progress", Map.of(
                            "done", i + 1, "total", loadLimit, "phase", "loading", "row", new LinkedHashMap<>(row)));
                }
            }

            rows.sort(Comparator
                    .comparingInt((Map<String, Object> r) -> sweepRank((String) r.get("status")))
                    .thenComparing((Map<String, Object> a, Map<String, Object> b) ->
                            Double.compare(((Number) b.get("p95Ms")).doubleValue(), ((Number) a.get("p95Ms")).doubleValue())));

            int passed = 0;
            int degraded = 0;
            int schemaRequired = 0;
            int authRequired = 0;
            int errors = 0;
            int skipped = 0;
            for (Map<String, Object> r : rows) {
                String st = (String) r.get("status");
                if ("PASS".equals(st)) passed++;
                else if ("DEGRADED".equals(st)) degraded++;
                else if ("SCHEMA".equals(st)) schemaRequired++;
                else if ("AUTH".equals(st)) authRequired++;
                else if ("SKIPPED".equals(st)) skipped++;
                else errors++;
            }

            latestSweepRows = List.copyOf(rows);
            telemetry.markLoadFinished();
            emitSweepFanoutFlow(baseUrl, rows, loadUsers, targetMs);
            if (events != null) {
                Map<String, Object> doneEv = new LinkedHashMap<>();
                doneEv.put("total", rows.size());
                doneEv.put("passed", passed);
                doneEv.put("degraded", degraded);
                doneEv.put("schemaRequired", schemaRequired);
                doneEv.put("authRequired", authRequired);
                doneEv.put("errors", errors);
                doneEv.put("skipped", skipped);
                doneEv.put("loadTested", loadLimit);
                doneEv.put("rows", rows);
                events.emit("sweep_done", doneEv);

                String summaryLine = "Sweep complete: " + rows.size() + " endpoints ("
                        + passed + " PASS, " + degraded + " DEGRADED, " + schemaRequired + " SCHEMA, "
                        + authRequired + " AUTH, " + errors + " ERROR"
                        + (skipped > 0 ? ", " + skipped + " SKIPPED (writes not sent)" : "") + ")";
                events.emit("verdict", Map.of(
                        "page", "ALL (" + rows.size() + " endpoints)",
                        "missed", degraded > 0 || errors > 0,
                        "line", summaryLine));
                if (fromChat || !rows.isEmpty()) {
                    events.emit("agent", Map.of("text", formatSweepSummary(rows, passed, degraded, schemaRequired, authRequired, errors, skipped, loadLimit, baseUrl, targetMs)));
                }
            }
        } catch (RuntimeException e) {
            telemetry.markLoadFinished();
            if (events != null) {
                events.emit("error", Map.of("text", "Endpoint sweep failed: " + e.getMessage()));
            }
        } finally {
            checkRunning.set(false);
            if (events != null) {
                events.emit("busy", Map.of("busy", false, "text", ""));
            }
        }
    }

    private static int sweepRank(String status) {
        if ("ERROR".equals(status)) return 0;
        if ("DEGRADED".equals(status)) return 1;
        if ("PASS".equals(status)) return 2;
        if ("SCHEMA".equals(status)) return 3;
        if ("AUTH".equals(status)) return 4;
        if ("SKIPPED".equals(status)) return 6;
        return 5;
    }

    private static String formatSweepSummary(List<Map<String, Object>> rows, int passed, int degraded,
                                             int schemaRequired, int authRequired, int errors, int skipped,
                                             int loadTested, String baseUrl, int targetMs) {
        StringBuilder sb = new StringBuilder();
        sb.append("Swept ").append(rows.size()).append(" endpoints at ").append(baseUrl)
                .append(" (target p95: ").append(targetMs).append(" ms, load-tested top ").append(loadTested).append(" public GETs):\n");
        sb.append("- PASS: ").append(passed)
                .append(" | DEGRADED: ").append(degraded)
                .append(" | SCHEMA (400/422): ").append(schemaRequired)
                .append(" | AUTH (401/403): ").append(authRequired)
                .append(" | ERROR: ").append(errors).append("\n");
        if (skipped > 0) {
            sb.append("- SKIPPED: ").append(skipped)
                    .append(" write routes (POST/PUT/PATCH/DELETE) were not sent; they may change data.\n");
        }
        int shown = Math.min(6, rows.size());
        sb.append("- Top findings:\n");
        for (int i = 0; i < shown; i++) {
            Map<String, Object> r = rows.get(i);
            sb.append("  * ").append(r.get("endpoint")).append(" -> ").append(r.get("status"))
                    .append(" (HTTP ").append(r.get("httpCode")).append(", ")
                    .append(r.get("p95Ms")).append(" ms");
            if (Boolean.TRUE.equals(r.get("loadTested"))) {
                sb.append(", ").append(r.get("rps")).append(" req/s");
            }
            sb.append(")\n");
        }
        return sb.toString().stripTrailing();
    }

    private String formatPolyglotAdvice(String question) {
        RepoAnalysis a = currentAnalysis;
        String repoLabel = a != null
                ? a.repoName() + " (" + a.primaryLanguage() + "/" + a.primaryFramework() + ")"
                : "cloned repository";
        String lang = a != null && a.primaryLanguage() != null ? a.primaryLanguage().toLowerCase() : "generic";
        double osCpu = currentOsCpuPct();
        StringBuilder sb = new StringBuilder();
        sb.append("Analysis for ").append(repoLabel).append(" (whole machine CPU ").append(Math.round(osCpu)).append("%):\n");

        List<Map<String, Object>> sweep = latestSweepRows;
        if (!sweep.isEmpty()) {
            int passed = 0, degraded = 0, schema = 0, auth = 0, errs = 0;
            List<Map<String, Object>> flagged = new ArrayList<>();
            for (Map<String, Object> r : sweep) {
                String st = String.valueOf(r.get("status"));
                if ("PASS".equals(st)) passed++;
                else if ("DEGRADED".equals(st)) { degraded++; flagged.add(r); }
                else if ("SCHEMA".equals(st)) schema++;
                else if ("AUTH".equals(st)) auth++;
                else if (!"SKIPPED".equals(st)) { errs++; flagged.add(r); }
            }
            sb.append("- Latest sweep across ").append(sweep.size()).append(" endpoints: ")
                    .append(passed).append(" PASS, ").append(degraded).append(" DEGRADED, ")
                    .append(schema).append(" SCHEMA (400/422), ").append(auth).append(" AUTH (401/403), ")
                    .append(errs).append(" ERROR.\n");
            if (!flagged.isEmpty()) {
                sb.append("- Endpoints needing attention:\n");
                int n = Math.min(6, flagged.size());
                for (int i = 0; i < n; i++) {
                    Map<String, Object> r = flagged.get(i);
                    sb.append("  * ").append(r.get("endpoint")).append(" -> ").append(r.get("status"))
                            .append(" (HTTP ").append(r.get("httpCode")).append(", p95/probe ")
                            .append(r.get("p95Ms")).append(" ms");
                    if (Boolean.TRUE.equals(r.get("loadTested"))) {
                        sb.append(", ").append(r.get("rps")).append(" req/s");
                    }
                    sb.append(")\n");
                }
            }
        } else if (latestCheck != null) {
            PolyglotRepoService.QuickCheckResult r = latestCheck;
            sb.append("- Latest check on ").append(r.method()).append(" ").append(r.path()).append(": ")
                    .append(r.verdict()).append(", peak ").append(Math.round(r.peakP95Ms()))
                    .append(" ms p95 at ").append(Math.round(r.peakRps())).append(" req/s");
            if (r.breakingPointUsers() != null) {
                sb.append(" (breaking point ~").append(r.breakingPointUsers()).append(" users)");
            }
            sb.append(".\n");
        } else {
            sb.append("- No Quick Check or All-Endpoints Sweep has been run on this repo yet.\n");
        }

        sb.append("- Recommended improvements:\n");
        if (lang.contains("python")) {
            sb.append("  1. Scale workers: run uvicorn with multiple workers (e.g. --workers 4) if single-worker saturation keeps whole machine CPU low while p95 spikes.\n");
            sb.append("  2. Avoid blocking the async event loop: move synchronous DB/HTTP/file calls in FastAPI routes to async drivers or asyncio.to_thread().\n");
            sb.append("  3. Cache or lightweight-ping health/metadata routes (e.g. /v1/health, /api/modules) instead of running heavy DB/LLM probes per request.\n");
            sb.append("  4. Reuse persistent HTTP/DB connection pools at app startup (lifespan) rather than opening new connections per request.\n");
        } else if (lang.contains("javascript") || lang.contains("typescript")) {
            sb.append("  1. Offload CPU/sync work from the Node.js event loop and run cluster/multiple worker instances.\n");
            sb.append("  2. Add connection pooling and short-TTL caching on slow read/health routes.\n");
        } else if (lang.contains("java")) {
            sb.append("  1. Batch per-row repository lookups (eliminate N+1 queries) and tune HikariCP/Tomcat worker threads.\n");
            sb.append("  2. Add short-TTL caching or async timeouts on slow downstream calls.\n");
        } else {
            sb.append("  1. Pool database/HTTP connections, cache read-heavy endpoints, and check worker concurrency limits.\n");
        }
        sb.append("- After applying a fix, click Run Quick Check or Check All Endpoints to verify p95 drops below ")
                .append(lastTargetP95Ms).append(" ms and export a PR Proof Card.");
        return sb.toString();
    }

    private void emitSweepFanoutFlow(String baseUrl, List<Map<String, Object>> rows, int loadUsers, int targetMs) {
        if (events == null || rows == null || rows.isEmpty()) return;

        int passed = 0;
        int degraded = 0;
        int schemaRequired = 0;
        int authRequired = 0;
        int errors = 0;
        int skipped = 0;
        for (Map<String, Object> r : rows) {
            String st = String.valueOf(r.get("status"));
            if ("PASS".equals(st)) passed++;
            else if ("DEGRADED".equals(st)) degraded++;
            else if ("SCHEMA".equals(st)) schemaRequired++;
            else if ("AUTH".equals(st)) authRequired++;
            else if ("SKIPPED".equals(st)) skipped++;
            else errors++;
        }

        List<Map<String, Object>> loadTestedRows = new ArrayList<>();
        List<Map<String, Object>> otherRows = new ArrayList<>();
        for (Map<String, Object> r : rows) {
            if (Boolean.TRUE.equals(r.get("loadTested"))) loadTestedRows.add(r);
            else otherRows.add(r);
        }
        loadTestedRows.sort((a, b) -> Double.compare(
                ((Number) b.get("p95Ms")).doubleValue(), ((Number) a.get("p95Ms")).doubleValue()));
        otherRows.sort(Comparator
                .comparingInt((Map<String, Object> r) -> sweepRank(String.valueOf(r.get("status"))))
                .thenComparing((a, b) -> Double.compare(
                        ((Number) b.get("p95Ms")).doubleValue(), ((Number) a.get("p95Ms")).doubleValue())));

        List<Map<String, Object>> selected = new ArrayList<>(rows.size());
        selected.addAll(loadTestedRows);
        selected.addAll(otherRows);
        if (selected.isEmpty()) return;

        double sumMs = 0.0;
        double totalRps = 0.0;
        for (Map<String, Object> r : selected) {
            sumMs += Math.max(1.0, ((Number) r.get("p95Ms")).doubleValue());
            totalRps += Math.max(0.0, ((Number) r.get("rps")).doubleValue());
        }
        if (sumMs <= 0.0) sumMs = 1.0;
        double effectiveTotalRps = Math.max(2.0, totalRps > 0.0 ? totalRps : selected.size() * 2.0);

        List<Map<String, Object>> nodes = new ArrayList<>();
        List<Map<String, Object>> edges = new ArrayList<>();

        nodes.add(flowNode("client", loadUsers + " users", "Sweep against " + baseUrl, "page", 0, 1.0, "neutral"));
        String appName = currentAnalysis != null
                ? currentAnalysis.primaryLanguage() + "." + currentAnalysis.primaryFramework()
                : "http.server";
        String appBand = (errors > 0 || degraded > 0) ? "warn" : "neutral";
        nodes.add(flowNode("app", appName, baseUrl, "method", 1, 1.0, appBand));
        edges.add(flowEdge("client", "app", effectiveTotalRps, 1.0, 0.6, false));

        List<String> hostSources = new ArrayList<>();
        List<String> schemaSources = new ArrayList<>();
        List<String> authSources = new ArrayList<>();
        List<String> errSources = new ArrayList<>();
        List<String> skipSources = new ArrayList<>();

        for (int i = 0; i < selected.size(); i++) {
            Map<String, Object> r = selected.get(i);
            String epId = "ep-" + i;
            String epLabel = String.valueOf(r.get("endpoint"));
            String st = String.valueOf(r.get("status"));
            double ms = ((Number) r.get("p95Ms")).doubleValue();
            double rps = ((Number) r.get("rps")).doubleValue();
            double share = Math.min(1.0, Math.max(0.01, ms / sumMs));
            String band = ("ERROR".equals(st) || ms > targetMs)
                    ? "bad"
                    : ("DEGRADED".equals(st) || ms > targetMs * 0.8 ? "warn" : "neutral");
            String full = epLabel + " (HTTP " + r.get("httpCode") + ", " + ms + " ms)";
            Map<String, Object> epNode = flowNode(epId, epLabel, full, "endpoint", 2, share, band);
            epNode.put("method", r.get("method"));
            epNode.put("path", r.get("path"));
            epNode.put("status", st);
            epNode.put("httpCode", ((Number) r.get("httpCode")).intValue());
            epNode.put("probeMs", ((Number) r.get("probeMs")).doubleValue());
            epNode.put("p95Ms", ms);
            epNode.put("rps", rps);
            epNode.put("errorRatePct", ((Number) r.get("errorRatePct")).doubleValue());
            epNode.put("loadTested", Boolean.TRUE.equals(r.get("loadTested")));
            nodes.add(epNode);
            edges.add(flowEdge("app", epId, Math.max(2.0, rps > 0.0 ? rps : 4.0), 1.0,
                    Math.max(0.25, Math.min(2.5, ms / 1000.0)), i == 0 && ("bad".equals(band) || "warn".equals(band))));

            if ("PASS".equals(st) || "DEGRADED".equals(st)) hostSources.add(epId);
            else if ("SCHEMA".equals(st)) schemaSources.add(epId);
            else if ("AUTH".equals(st)) authSources.add(epId);
            else if ("SKIPPED".equals(st)) skipSources.add(epId);
            else errSources.add(epId);
        }

        double osCpu = currentOsCpuPct();
        String cpuBand = osCpu >= 85.0 ? "bad" : (osCpu >= 65.0 ? "warn" : "neutral");
        nodes.add(flowNode("host", "Whole machine CPU " + Math.round(osCpu) + "%", "Whole machine CPU (all processes, not only the app)",
                "host", 3, Math.min(1.0, Math.max(0.0, osCpu / 100.0)), cpuBand));
        if (hostSources.isEmpty()) {
            edges.add(flowEdge("app", "host", 2.0, 1.0, 0.5, false));
        } else {
            for (String src : hostSources) {
                edges.add(flowEdge(src, "host", 4.0, 1.0, 0.5, false));
            }
        }

        if (schemaRequired > 0) {
            nodes.add(flowNode("schema-gate", "Schema 400/422 (" + schemaRequired + ")",
                    schemaRequired + " write routes require request body", "host", 3,
                    Math.min(1.0, schemaRequired / (double) Math.max(1, rows.size())), "neutral"));
            if (schemaSources.isEmpty()) {
                edges.add(flowEdge("app", "schema-gate", Math.max(2.0, schemaRequired), 1.0, 0.7, false));
            } else {
                for (String src : schemaSources) {
                    edges.add(flowEdge(src, "schema-gate", 3.0, 1.0, 0.7, false));
                }
            }
        }

        if (authRequired > 0) {
            nodes.add(flowNode("auth-gate", "Auth 401/403 (" + authRequired + ")",
                    authRequired + " endpoints require auth", "host", 3,
                    Math.min(1.0, authRequired / (double) Math.max(1, rows.size())), "warn"));
            if (authSources.isEmpty()) {
                edges.add(flowEdge("app", "auth-gate", Math.max(2.0, authRequired), 1.0, 0.7, false));
            } else {
                for (String src : authSources) {
                    edges.add(flowEdge(src, "auth-gate", 3.0, 1.0, 0.7, false));
                }
            }
        }

        if (skipped > 0) {
            nodes.add(flowNode("skip-gate", "Writes not sent (" + skipped + ")",
                    skipped + " write routes skipped; they may change data", "host", 3,
                    Math.min(1.0, skipped / (double) Math.max(1, rows.size())), "neutral"));
            for (String src : skipSources) {
                edges.add(flowEdge(src, "skip-gate", 2.0, 1.0, 0.7, false));
            }
        }

        if (errors > 0) {
            nodes.add(flowNode("err-sink", "Errors (" + errors + ")",
                    errors + " endpoints returned 5xx/404/timeout", "host", 3,
                    Math.min(1.0, errors / (double) Math.max(1, rows.size())), "bad"));
            if (errSources.isEmpty()) {
                edges.add(flowEdge("app", "err-sink", Math.max(2.0, errors), 1.0, 0.8, true));
            } else {
                for (String src : errSources) {
                    edges.add(flowEdge(src, "err-sink", 3.0, 1.0, 0.8, true));
                }
            }
        }

        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("tag", "stepup");
        flow.put("page", "ALL (" + rows.size() + " endpoints)");
        flow.put("label", passed + " PASS, " + degraded + " DEGRADED, " + schemaRequired + " SCHEMA, "
                + authRequired + " AUTH, " + errors + " ERROR");
        flow.put("measured", true);
        flow.put("sampleRatio", 1.0);
        flow.put("dotScale", Math.max(1, (int) Math.ceil(effectiveTotalRps / 40.0)));
        flow.put("maxDots", 400);
        flow.put("nodes", nodes);
        flow.put("edges", edges);
        events.emit("flow", flow);
    }

    private void runCheckAsync(PolyglotRepoService.QuickCheckRequest req, String pageLabel, int targetMs, boolean fromChat) {
        if (fromChat) {
            Duration estimate = Duration.ofSeconds((long) req.levels().size() * req.secondsPerLevel());
            boolean yes;
            try {
                yes = approver.approve(new Approver.Proposal(pageLabel, req.levels(), req.secondsPerLevel(), estimate));
            } catch (RuntimeException e) {
                yes = false;
            }
            if (!yes) {
                checkRunning.set(false);
                if (events != null) {
                    events.emit("agent", Map.of("text", "Not run: no load test on " + pageLabel + " without your yes."));
                }
                return;
            }
            if (events != null) {
                events.emit("busy", Map.of("busy", true, "text", "Testing " + pageLabel + " (" + req.levels() + " users)..."));
            }
        }
        telemetry.resetLoadTest(pageLabel);
        String sessionId = "qc-" + System.currentTimeMillis();
        if (events != null) {
            events.emit("notice", Map.of("text", "Starting Quick Check on " + pageLabel + " (" + req.baseUrl() + ")..."));
            emitPolyglotFlow(pageLabel, "starting " + req.levels().get(0) + " users", false,
                    req.levels().get(0), 1.0, 0.0, targetMs, req.baseUrl(), findHandlerHint(pageLabel));
            events.emit("progress", Map.of("tag", "stepup", "state", "warmup", "page", pageLabel, "users", req.levels().get(0)));
        }
        try {
            PolyglotRepoService.QuickCheckResult result = repoService.runQuickCheck(req, prog -> {
                double errPct = prog.requests() > 0 ? (prog.errors() * 100.0) / prog.requests() : 0.0;
                // progress measures avg and p95 only: p50 and p99 stay "not measured", never estimated
                telemetry.updateLiveLoad(pageLabel, prog.users(), prog.rps(), prog.avgMs(), null, prog.p95Ms(), null,
                        errPct, prog.requests(), prog.errors(), prog.phase());
                if (events != null) {
                    Map<String, Object> pe = new LinkedHashMap<>();
                    pe.put("tag", "stepup");
                    pe.put("state", "live");
                    pe.put("page", pageLabel);
                    pe.put("users", prog.users());
                    pe.put("seconds", req.secondsPerLevel());
                    pe.put("elapsedSeconds", Math.max(1, prog.elapsedMs() / 1000));
                    pe.put("requests", prog.requests());
                    pe.put("errors", prog.errors());
                    pe.put("avgMs", prog.avgMs());
                    pe.put("p95Ms", prog.p95Ms());
                    events.emit("progress", pe);
                }
            });

            if (baselineCheck == null) baselineCheck = result;
            latestCheck = result;

            for (PolyglotRepoService.LevelSummary lvl : result.levels()) {
                telemetry.recordLevelPoint(new TelemetryCollector.LevelPoint(
                        lvl.users(), lvl.rps(), lvl.p50Ms(), lvl.p95Ms(), lvl.p99Ms(), lvl.errorRatePercent()));
                if (events != null) {
                    Map<String, Object> le = new LinkedHashMap<>();
                    le.put("tag", "stepup");
                    le.put("session", sessionId);
                    le.put("page", pageLabel);
                    le.put("users", lvl.users());
                    le.put("seconds", req.secondsPerLevel());
                    le.put("requests", lvl.requests());
                    le.put("errors", lvl.errors());
                    le.put("avgMs", lvl.avgMs());
                    le.put("p50Ms", lvl.p50Ms());
                    le.put("p95Ms", lvl.p95Ms());
                    le.put("p99Ms", lvl.p99Ms());
                    le.put("meetsTarget", lvl.p95Ms() <= targetMs && lvl.errorRatePercent() < 1.0);
                    events.emit("level", le);
                    emitPolyglotFlow(pageLabel,
                            lvl.users() + " users, p95 " + Math.round(lvl.p95Ms()) + " ms",
                            true, lvl.users(), lvl.rps(), lvl.p95Ms(), targetMs,
                            req.baseUrl(), findHandlerHint(pageLabel));
                }
            }

            if (!result.levels().isEmpty()) {
                PolyglotRepoService.LevelSummary last = result.levels().get(result.levels().size() - 1);
                telemetry.updateLiveLoad(pageLabel, last.users(), last.rps(), last.avgMs(), last.p50Ms(), last.p95Ms(), last.p99Ms(),
                        last.errorRatePercent(), result.totalRequests(), result.totalErrors(), "done");
            }
            telemetry.markLoadFinished();

            if (events != null) {
                boolean missed = result.peakP95Ms() > targetMs || result.breakingPointUsers() != null;
                events.emit("verdict", Map.of("page", pageLabel, "missed", missed, "line", result.summaryText()));
                events.emit("quick_check_done", Map.of(
                        "page", pageLabel,
                        "verdict", result.verdict(),
                        "peakRps", result.peakRps(),
                        "baselineP95Ms", result.baselineP95Ms(),
                        "peakP95Ms", result.peakP95Ms(),
                        "summary", result.summaryText()));
                if (fromChat) {
                    events.emit("agent", Map.of("text", formatChatSummary(result, req, targetMs)));
                }
            }
        } catch (AngioException | RuntimeException e) {
            telemetry.markLoadFinished();
            if (events != null) {
                String msg = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                events.emit("quick_check_done", Map.of("page", pageLabel, "error", msg));
                events.emit("error", Map.of("text", "Quick Check failed: " + msg));
                if (fromChat) {
                    events.emit("agent", Map.of("text",
                            "Could not test " + pageLabel + " at " + req.baseUrl() + ": " + msg
                                    + "\nMake sure the app is running (click Start App or Attach in the Any-Repo bar above)."));
                }
            }
        } finally {
            checkRunning.set(false);
            if (fromChat && events != null) {
                events.emit("busy", Map.of("busy", false, "text", ""));
            }
        }
    }

    private String formatChatSummary(PolyglotRepoService.QuickCheckResult r, PolyglotRepoService.QuickCheckRequest req, int targetMs) {
        String repoLabel = currentAnalysis != null
                ? currentAnalysis.repoName() + " (" + currentAnalysis.primaryLanguage() + "/" + currentAnalysis.primaryFramework() + ")"
                : "active repo";
        StringBuilder sb = new StringBuilder();
        sb.append("Measured ").append(r.method()).append(" ").append(r.path())
                .append(" on ").append(repoLabel).append(" at ").append(req.baseUrl()).append(":\n");
        sb.append("- Verdict: ").append(r.verdict()).append(" (").append(r.summaryText()).append(")\n");
        sb.append("- Total: ").append(r.totalRequests()).append(" requests, ")
                .append(r.totalErrors()).append(" errors, peak ")
                .append(Math.round(r.peakRps() * 10.0) / 10.0).append(" req/s\n");
        sb.append("- Target p95: ").append(targetMs).append(" ms (baseline ")
                .append(Math.round(r.baselineP95Ms())).append(" ms, peak ")
                .append(Math.round(r.peakP95Ms())).append(" ms)\n");
        for (PolyglotRepoService.LevelSummary lvl : r.levels()) {
            sb.append("  * ").append(lvl.users()).append(" users: p50 ")
                    .append(Math.round(lvl.p50Ms())).append(" ms, p95 ")
                    .append(Math.round(lvl.p95Ms())).append(" ms, p99 ")
                    .append(lvl.p99Ms() == null ? "-" : Math.round(lvl.p99Ms()) + " ms").append(", ")
                    .append(Math.round(lvl.rps() * 10.0) / 10.0).append(" req/s, ")
                    .append(Math.round(lvl.errorRatePercent() * 10.0) / 10.0).append("% errors\n");
        }
        if (r.breakingPointUsers() != null) {
            sb.append("- Breaking point: ").append(r.breakingPointUsers()).append(" users");
            if (r.breakingPointReason() != null && !r.breakingPointReason().isBlank()) {
                sb.append(" (").append(r.breakingPointReason()).append(")");
            }
            sb.append('\n');
        }
        if (r.health() != null && !r.health().ok()) {
            sb.append("- Note: target health check returned ")
                    .append(r.health().error() != null ? r.health().error() : "HTTP " + r.health().statusCode())
                    .append(". Click Start App or Attach if the server is not running yet.");
        }
        return sb.toString().strip();
    }

    /** Generates a PR Proof Card (Markdown + SVG) from explicit payload, latest proof event, or Quick Check runs. */
    public Map<String, Object> generateProofCard(JsonNode body) {
        PrProofCard.Input input = null;

        if (body != null && body.has("beforeP95Ms") && body.has("afterP95Ms")) {
            String title = textOr(body, "title", "Performance Fix Proof");
            String page = textOr(body, "page", "GET /");
            double beforeP95 = body.path("beforeP95Ms").asDouble();
            double afterP95 = body.path("afterP95Ms").asDouble();
            int targetMs = body.path("targetP95Ms").isInt() ? body.path("targetP95Ms").asInt() : lastTargetP95Ms;
            int users = body.path("users").isInt() ? body.path("users").asInt() : 20;
            Double beforeRps = body.path("beforeRps").isNumber() ? body.path("beforeRps").asDouble() : null;
            Double afterRps = body.path("afterRps").isNumber() ? body.path("afterRps").asDouble() : null;
            Integer passed = body.path("testsPassed").isInt() ? body.path("testsPassed").asInt() : null;
            Integer total = body.path("testsTotal").isInt() ? body.path("testsTotal").asInt() : null;
            input = PrProofCard.fromLoadRun(title, page, beforeP95, afterP95, targetMs, users, beforeRps, afterRps, passed, total);
        } else if (lastProofEvent != null) {
            input = PrProofCard.fromProofMap(lastProofEvent, lastTargetP95Ms);
        } else if (latestCheck != null) {
            PolyglotRepoService.QuickCheckResult before = baselineCheck != null ? baselineCheck : latestCheck;
            PolyglotRepoService.QuickCheckResult after = latestCheck;
            String title = currentAnalysis != null ? currentAnalysis.repoName() + " (" + currentAnalysis.primaryLanguage() + ")" : "DevBuddy Load Check";
            String page = after.method() + " " + after.path();
            double beforeP95 = before == after ? Math.max(after.peakP95Ms(), after.baselineP95Ms()) : before.peakP95Ms();
            double afterP95 = before == after ? after.baselineP95Ms() : after.peakP95Ms();
            int users = after.levels().isEmpty() ? 1 : after.levels().get(after.levels().size() - 1).users();
            input = PrProofCard.fromLoadRun(title, page, beforeP95, afterP95, lastTargetP95Ms, users,
                    before.peakRps(), after.peakRps(), null, null);
        } else {
            return Map.of("ok", false, "why", "No load check or proof run recorded yet. Run a Quick Check or Prove a Fix first.");
        }

        PrProofCard.Card card = PrProofCard.generate(input);
        latestCard = card;
        return Map.of("ok", true, "card", card.toJson());
    }

    public Optional<String> latestCardSvg() {
        return latestCard == null ? Optional.empty() : Optional.ofNullable(latestCard.svg());
    }

    public List<Map<String, Object>> knobsCatalog() {
        return ExperimentKnobs.catalogJson();
    }

    private void emitProgress(String msg) {
        if (events != null && msg != null && !msg.isBlank()) {
            events.emit("repo_progress", Map.of("text", msg));
        }
    }

    private void emitInitialAnalysisFlow(RepoAnalysis analysis) {
        if (events == null || analysis == null) return;
        List<Map<String, Object>> nodes = new ArrayList<>();
        List<Map<String, Object>> edges = new ArrayList<>();

        nodes.add(flowNode("client", "HTTP Clients", analysis.suggestedBaseUrl(), "page", 0, 1.0, "neutral"));
        String appName = analysis.primaryLanguage() + "." + analysis.primaryFramework();
        nodes.add(flowNode("app", appName, analysis.repoName() + " (" + analysis.runtime() + ")", "method", 1, 1.0, "neutral"));
        edges.add(flowEdge("client", "app", 1.0, 1.0, 1.0, false));

        List<PolyglotEndpoint> eps = analysis.endpoints();
        int count = eps.size();
        if (count == 0) {
            String fallbackPath = analysis.healthPath() != null ? analysis.healthPath() : "/";
            String fallback = "GET " + fallbackPath;
            Map<String, Object> epNode = flowNode("ep-0", fallback, analysis.suggestedBaseUrl(), "endpoint", 2, 1.0, "neutral");
            epNode.put("method", "GET");
            epNode.put("path", fallbackPath);
            epNode.put("loadTested", false);
            nodes.add(epNode);
            edges.add(flowEdge("app", "ep-0", 1.0, 1.0, 1.0, false));
        } else {
            for (int i = 0; i < count; i++) {
                PolyglotEndpoint ep = eps.get(i);
                String id = "ep-" + i;
                String label = ep.method() + " " + ep.path();
                String full = ep.file().isEmpty() ? label : ep.file() + ":" + ep.line();
                Map<String, Object> epNode = flowNode(id, label, full, "endpoint", 2, 1.0, "neutral");
                epNode.put("method", ep.method());
                epNode.put("path", ep.path());
                epNode.put("loadTested", false);
                nodes.add(epNode);
                edges.add(flowEdge("app", id, 1.0, 1.0, 1.0, false));
            }
        }

        String primaryPage = count > 0 ? eps.get(0).display() : "GET " + analysis.healthPath();
        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("tag", "stepup");
        flow.put("page", primaryPage);
        flow.put("label", analysis.endpoints().size() + " endpoints detected");
        flow.put("measured", false);
        flow.put("sampleRatio", 1.0);
        flow.put("dotScale", 1);
        flow.put("maxDots", 400);
        flow.put("nodes", nodes);
        flow.put("edges", edges);
        events.emit("flow", flow);
    }

    private void emitPolyglotFlow(String pageLabel, String label, boolean measured, int users,
                                  double rps, double p95Ms, int targetMs, String baseUrl, String handlerHint) {
        if (events == null) return;
        String band = !measured ? "neutral"
                : (p95Ms > targetMs ? "bad" : (p95Ms > targetMs * 0.8 ? "warn" : "neutral"));
        double osCpu = currentOsCpuPct();
        String cpuBand = !measured ? "neutral"
                : (osCpu >= 85.0 ? "bad" : (osCpu >= 65.0 ? "warn" : "neutral"));
        String appName = currentAnalysis != null
                ? currentAnalysis.primaryLanguage() + "." + currentAnalysis.primaryFramework()
                : "http.server";
        String appFull = currentAnalysis != null
                ? currentAnalysis.repoName() + " @ " + baseUrl
                : baseUrl;

        List<Map<String, Object>> nodes = new ArrayList<>();
        nodes.add(flowNode("client", users + " users", "Virtual users against " + baseUrl, "page", 0, 1.0, "neutral"));
        nodes.add(flowNode("app", appName, appFull, "method", 1, 1.0, band));
        Map<String, Object> epNode = flowNode("endpoint", pageLabel, handlerHint != null ? handlerHint : baseUrl, "endpoint", 2, 1.0, band);
        int sp = pageLabel != null ? pageLabel.indexOf(' ') : -1;
        if (sp > 0 && sp + 1 < pageLabel.length()) {
            epNode.put("method", pageLabel.substring(0, sp));
            epNode.put("path", pageLabel.substring(sp + 1));
        } else {
            epNode.put("method", "GET");
            epNode.put("path", pageLabel != null ? pageLabel : "/");
        }
        epNode.put("loadTested", measured);
        if (measured) {
            epNode.put("p95Ms", Math.round(p95Ms * 10.0) / 10.0);
            epNode.put("rps", Math.round(rps * 10.0) / 10.0);
            epNode.put("status", p95Ms > targetMs ? "DEGRADED" : "PASS");
        }
        nodes.add(epNode);
        nodes.add(flowNode("host", "Whole machine CPU " + Math.round(osCpu) + "%", "Whole machine CPU (all processes, not only the app)",
                "host", 3, Math.min(1.0, Math.max(0.0, osCpu / 100.0)), cpuBand));

        double rate = Math.max(1.0, rps);
        double travel = measured ? Math.max(0.25, Math.min(3.0, p95Ms / 1000.0)) : 1.0;
        boolean heavy = measured && p95Ms > targetMs;

        List<Map<String, Object>> edges = List.of(
                flowEdge("client", "app", rate, 1.0, travel, heavy),
                flowEdge("app", "endpoint", rate, 1.0, travel, heavy),
                flowEdge("endpoint", "host", rate, 1.0, travel, false)
        );

        Map<String, Object> flow = new LinkedHashMap<>();
        flow.put("tag", "stepup");
        flow.put("page", pageLabel);
        flow.put("label", label);
        flow.put("measured", measured);
        flow.put("sampleRatio", 1.0);
        flow.put("dotScale", Math.max(1, (int) Math.ceil(rate / 40.0)));
        flow.put("maxDots", 400);
        flow.put("nodes", nodes);
        flow.put("edges", edges);
        events.emit("flow", flow);
    }

    private double currentOsCpuPct() {
        if (telemetry == null) return 0.0;
        Map<String, Object> snap = telemetry.latest();
        if (snap != null && snap.get("system") instanceof Map<?, ?> sys && sys.get("systemCpuPct") instanceof Number n) {
            return n.doubleValue();
        }
        return 0.0;
    }

    private String findHandlerHint(String pageLabel) {
        if (currentAnalysis == null || pageLabel == null) return null;
        for (PolyglotEndpoint ep : currentAnalysis.endpoints()) {
            if (pageLabel.equalsIgnoreCase(ep.display())) {
                return ep.file().isEmpty() ? ep.handler() : ep.file() + ":" + ep.line();
            }
        }
        return null;
    }

    private static Map<String, Object> flowNode(String id, String name, String full, String kind,
                                                int col, double share, String band) {
        Map<String, Object> n = new LinkedHashMap<>();
        n.put("id", id);
        n.put("name", name);
        n.put("full", full == null ? name : full);
        n.put("kind", kind);
        n.put("col", col);
        n.put("share", share);
        n.put("band", band);
        return n;
    }

    private static Map<String, Object> flowEdge(String from, String to, double rate,
                                                double callsPerRequest, double travelSeconds, boolean heaviest) {
        Map<String, Object> e = new LinkedHashMap<>();
        e.put("from", from);
        e.put("to", to);
        e.put("rate", rate);
        e.put("callsPerRequest", callsPerRequest);
        e.put("travelSeconds", travelSeconds);
        e.put("heaviest", heaviest);
        return e;
    }

    private static List<Integer> parseLevels(JsonNode body) {
        if (body != null && body.path("levels").isArray() && !body.path("levels").isEmpty()) {
            List<Integer> out = new ArrayList<>();
            for (JsonNode n : body.path("levels")) {
                if (n.isInt() && n.asInt() > 0 && n.asInt() <= 500) out.add(n.asInt());
            }
            if (!out.isEmpty()) return out;
        }
        return List.of(5, 15, 30);
    }

    private static String textOr(JsonNode body, String field, String fallback) {
        if (body == null) return fallback;
        JsonNode n = body.path(field);
        return n.isTextual() && !n.asText().isBlank() ? n.asText() : fallback;
    }

    @Override
    public void close() {
        runner.shutdownNow();
        try {
            repoService.close();
        } catch (RuntimeException ignored) {
            // best-effort cleanup
        }
    }
}
