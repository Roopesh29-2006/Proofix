package com.proofix.agent.polyglot;

import com.proofix.runner.angio.LatencyStats;
import com.proofix.runner.angio.LoadGenerator;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** A level shows only percentiles the load generator measured; p99 is not measured, so it is null, not estimated. */
class MeasuredPercentilesTest {

    /** 100 answers of 1, 2, ... 100 ms, in a shuffled order. */
    static long[] oneToHundredMs() {
        long[] nanos = new long[100];
        for (int i = 0; i < 100; i++) nanos[i] = ((i * 37) % 100 + 1) * 1_000_000L;
        return nanos;
    }

    @Test
    void aLevelsPercentilesAreTheMeasuredOnes() {
        LatencyStats stats = LatencyStats.of(oneToHundredMs());
        LoadGenerator.Result res = new LoadGenerator.Result(0L, 10_000_000_000L, 100, 100, 0, Map.of(), stats, 10.0, false);

        PolyglotRepoService.LevelSummary s = PolyglotRepoService.summarize(5, res);

        assertEquals(50.0, s.p50Ms(), "nearest-rank median of 1..100 ms");
        assertEquals(95.0, s.p95Ms(), "nearest-rank 95th percentile of 1..100 ms");
        assertEquals(100.0, s.maxMs());
        assertEquals(50.5, s.avgMs());
        assertEquals(stats.p50Nanos() / 1e6, s.p50Ms());
        assertEquals(stats.p95Nanos() / 1e6, s.p95Ms());
        assertNull(s.p99Ms(), "p99 is not measured, so it is not shown (no estimate from p95 and max)");
    }

    @Test
    void fewerThanAHundredAnswersStillGetNoMadeUpP99() {
        LatencyStats stats = LatencyStats.of(new long[]{5_000_000L, 7_000_000L, 9_000_000L});
        LoadGenerator.Result res = new LoadGenerator.Result(0L, 1_000_000_000L, 3, 3, 0, Map.of(), stats, 3.0, false);
        PolyglotRepoService.LevelSummary s = PolyglotRepoService.summarize(1, res);
        assertEquals(7.0, s.p50Ms());
        assertEquals(9.0, s.p95Ms());
        assertNull(s.p99Ms(), "before, p99 was set to the slowest answer here");
    }
}
