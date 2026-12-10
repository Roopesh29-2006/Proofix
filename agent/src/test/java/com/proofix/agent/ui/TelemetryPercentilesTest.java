package com.proofix.agent.ui;

import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The live telemetry shows p50 and p99 only when measured: never avg x 0.85 or p95 x 1.25. */
class TelemetryPercentilesTest {

    @SuppressWarnings("unchecked")
    private static Map<String, Object> load(TelemetryCollector tc) {
        return (Map<String, Object>) tc.sampleNow().get("load");
    }

    @SuppressWarnings("unchecked")
    private static String latencyLine(TelemetryCollector tc) {
        Map<String, Object> calc = (Map<String, Object>) tc.sampleNow().get("calculations");
        return String.valueOf(((Map<String, Object>) calc.get("latencyPercentiles")).get("value"));
    }

    @Test
    void measuredValuesAreShownAsTheyAre() {
        try (TelemetryCollector tc = new TelemetryCollector(0)) {
            tc.updateLiveLoad("GET /a", 5, 10.0, 52.0, 50.0, 95.0, 99.0, 0.0, 100, 0, "running");
            Map<String, Object> load = load(tc);
            assertEquals(50.0, load.get("p50Ms"));
            assertEquals(95.0, load.get("p95Ms"));
            assertEquals(99.0, load.get("p99Ms"));
        }
    }

    @Test
    void unmeasuredP50AndP99AreNullAndShownAsADash() {
        try (TelemetryCollector tc = new TelemetryCollector(0)) {
            tc.updateLiveLoad("GET /a", 5, 10.0, 52.0, null, 95.0, null, 0.0, 100, 0, "running");
            Map<String, Object> load = load(tc);
            assertNull(load.get("p50Ms"));
            assertEquals(95.0, load.get("p95Ms"));
            assertNull(load.get("p99Ms"));
            String line = latencyLine(tc);
            assertTrue(line.contains("p50 -") && line.contains("p99 -"), line);
            assertTrue(line.contains("p95 95.0 ms"), line);
        }
    }

    @Test
    void aLiveProgressEventGetsNoEstimatedPercentiles() {
        Events events = new Events();
        try (TelemetryCollector tc = new TelemetryCollector(0)) {
            tc.attachEvents(events);
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("tag", "stepup");
            e.put("state", "live");
            e.put("page", "GET /a");
            e.put("users", 5);
            e.put("requests", 100);
            e.put("errors", 0);
            e.put("elapsedSeconds", 10);
            e.put("avgMs", 40.0);
            e.put("p95Ms", 80.0);
            events.emit("progress", e);
            Map<String, Object> load = load(tc);
            assertEquals(80.0, load.get("p95Ms"));
            assertNull(load.get("p50Ms"), "not avg x 0.85");
            assertNull(load.get("p99Ms"), "not p95 x 1.25");
        }
    }

    @Test
    void aLevelEventKeepsItsMeasuredP50AndLeavesP99Unmeasured() {
        Events events = new Events();
        try (TelemetryCollector tc = new TelemetryCollector(0)) {
            tc.attachEvents(events);
            Map<String, Object> e = new LinkedHashMap<>();
            e.put("tag", "stepup");
            e.put("page", "GET /a");
            e.put("users", 5);
            e.put("seconds", 10);
            e.put("requests", 100);
            e.put("errors", 0);
            e.put("avgMs", 52.0);
            e.put("p50Ms", 50.0);
            e.put("p95Ms", 95.0);
            events.emit("level", e);
            Map<String, Object> load = load(tc);
            assertEquals(50.0, load.get("p50Ms"));
            assertEquals(95.0, load.get("p95Ms"));
            assertNull(load.get("p99Ms"));
        }
    }

    @Test
    void theTailRatioRuleNeedsBothMeasured() {
        try (TelemetryCollector tc = new TelemetryCollector(0)) {
            tc.updateLiveLoad("GET /a", 5, 10.0, 52.0, 50.0, 95.0, null, 0.0, 100, 0, "running");
            @SuppressWarnings("unchecked")
            Map<String, Object> calc = (Map<String, Object>) tc.sampleNow().get("calculations");
            @SuppressWarnings("unchecked")
            List<Map<String, Object>> rules = (List<Map<String, Object>>) calc.get("bottleneckTriggers");
            Map<String, Object> tail = rules.stream()
                    .filter(r -> String.valueOf(r.values()).contains("p99/p50")).findFirst().orElseThrow();
            assertTrue(String.valueOf(tail.values()).contains("not measured"), String.valueOf(tail));
        }
    }
}
