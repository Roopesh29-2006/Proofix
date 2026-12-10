package com.proofix.agent.relate;

import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * The levels of {@code devbuddy test} reports ({@code report.json}): each level is one measured
 * run at a fixed request rate, with its measured p50/p95/p99 and, per page, its p95 and errors.
 * The run id is the report's folder stamp (or, when the folder has no stamp, the file's write time)
 * plus the level number.
 */
public final class RateReports {
    private RateReports() {}

    private static final Pattern STAMP = Pattern.compile("\\d{8}-\\d{6}");
    private static final DateTimeFormatter ID = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss").withZone(ZoneOffset.UTC);

    public record Page(String method, String path, Double p95Ms, Long errors) {}

    public record Level(String id, String date, Double perSecond, Double p50Ms, Double p95Ms, Double p99Ms, List<Page> pages) {}

    /** The report files under {@code dir}: {@code dir/report.json} or {@code dir/<stamp>/report.json}, sorted. */
    public static List<Path> find(Path dir) throws IOException {
        List<Path> out = new ArrayList<>();
        if (Files.isRegularFile(dir) && dir.getFileName().toString().equals("report.json")) return List.of(dir);
        if (!Files.isDirectory(dir)) return out;
        if (Files.isRegularFile(dir.resolve("report.json"))) out.add(dir.resolve("report.json"));
        try (var s = Files.list(dir)) {
            s.filter(Files::isDirectory).filter(d -> Files.isRegularFile(d.resolve("report.json"))).sorted()
                    .forEach(d -> out.add(d.resolve("report.json")));
        }
        return out;
    }

    public static List<Level> read(Path reportJson) throws IOException {
        Map<?, ?> root = new ObjectMapper().readValue(reportJson.toFile(), Map.class);
        if (!(root.get("measured") instanceof Map<?, ?> measured) || !(measured.get("levels") instanceof List<?> levels)) return List.of();
        String folder = reportJson.toAbsolutePath().getParent().getFileName().toString();
        var written = Files.getLastModifiedTime(reportJson).toInstant();
        String stamp = STAMP.matcher(folder).matches() ? folder : ID.format(written);
        String date = written.truncatedTo(java.time.temporal.ChronoUnit.SECONDS).toString();
        List<Level> out = new ArrayList<>();
        int n = 0;
        for (Object o : levels) {
            n++;
            if (!(o instanceof Map<?, ?> lv)) continue;
            List<Page> pages = new ArrayList<>();
            if (lv.get("pages") instanceof List<?> ps) {
                for (Object p : ps) {
                    if (!(p instanceof Map<?, ?> pm) || !(pm.get("page") instanceof String page)) continue;
                    int sp = page.indexOf(' ');
                    if (sp < 0) continue;
                    pages.add(new Page(page.substring(0, sp), page.substring(sp + 1), num(pm.get("p95Ms")), count(pm.get("errors"))));
                }
            }
            out.add(new Level("test-" + stamp + "-level-" + n, date, num(lv.get("offeredPerSecond")), num(lv.get("p50Ms")),
                    num(lv.get("p95Ms")), num(lv.get("p99Ms")), pages));
        }
        return out;
    }

    static Double num(Object o) {
        return o instanceof Number x && Double.isFinite(x.doubleValue()) ? x.doubleValue() : null;
    }

    /** A count, or the sum of a map of counts (the level's errors by kind). */
    static Long count(Object o) {
        if (o instanceof Number x) return x.longValue();
        if (o instanceof Map<?, ?> m) {
            long sum = 0;
            for (Object v : m.values()) {
                if (!(v instanceof Number x)) return null;
                sum += x.longValue();
            }
            return sum;
        }
        return null;
    }
}
