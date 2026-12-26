package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.lang.reflect.Method;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class NuvioSyncBenchmarkTest {
    private static final long NOW = Instant.parse("2026-12-25T18:00:00Z").toEpochMilli();
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 25);

    private static final class Fixture {
        final JSONArray progressRows = new JSONArray();
        final JSONArray watchedRows = new JSONArray();
        final Map<String, JSONObject> libMap = new LinkedHashMap<>();
        final Map<String, JSONObject> metaMap = new LinkedHashMap<>();

        Fixture() throws Exception {
            // 1,000 progress rows (including 8 active series with 10,000 episodes each)
            for (int i = 0; i < 1_000; i++) {
                boolean isSeries = i < 8 || (i % 3 == 0);
                String id = isSeries ? ("tt" + (3000000 + (i < 8 ? i : (i % 120)))) : ("tt" + (1000000 + i));
                JSONObject row = new JSONObject()
                        .put("content_id", id)
                        .put("content_type", isSeries ? "series" : "movie")
                        .put("video_id", isSeries ? (id + ":10:5") : id)
                        .put("position", isSeries ? 2700_000L : 1200_000L)
                        .put("duration", 2700_000L)
                        .put("last_watched", NOW - (long) i * 60_000L);
                if (isSeries) {
                    row.put("season", 10).put("episode", 5);
                }
                progressRows.put(row);
            }

            // 10,000 watched rows (4,000 movies + 6,000 series episodes)
            for (int i = 0; i < 10_000; i++) {
                if (i < 4_000) {
                    watchedRows.put(new JSONObject()
                            .put("content_id", "tt" + (2000000 + (i % 2500)))
                            .put("content_type", "movie")
                            .put("watched_at", NOW - (long) i * 1000L));
                } else {
                    int seriesIdx = i % 200;
                    String id = "tt" + (3000000 + seriesIdx);
                    int s = 1 + ((i / 200) % 10);
                    int e = 1 + ((i / 2000) % 20);
                    watchedRows.put(new JSONObject()
                            .put("content_id", id)
                            .put("content_type", "series")
                            .put("season", s)
                            .put("episode", e)
                            .put("watched_at", NOW - (long) (i - 4_000) * 5_000L));
                }
            }

            // 8 series with 10,000 episodes each (stored in reverse order)
            for (int sIdx = 0; sIdx < 8; sIdx++) {
                String id = "tt" + (3000000 + sIdx);
                JSONArray videos = new JSONArray();
                for (int k = 10_000; k >= 1; k--) {
                    int season = 1 + ((k - 1) / 500);
                    int episode = 1 + ((k - 1) % 500);
                    String released = k > 9995
                            ? "2027-01-" + String.format("%02d", k - 9990) + "T00:00:00Z"
                            : "2025-06-01T00:00:00Z";
                    videos.put(new JSONObject()
                            .put("id", id + ":" + season + ":" + episode)
                            .put("season", season)
                            .put("episode", episode)
                            .put("released", released));
                }
                metaMap.put("series:" + id, new JSONObject()
                        .put("name", "Series " + sIdx)
                        .put("poster", "https://example.test/" + id + ".jpg")
                        .put("genres", new JSONArray().put("Drama"))
                        .put("videos", videos));
            }
        }
    }

    @Test
    public void benchmarkSharedSyncIndexPipeline() throws Exception {
        Fixture f = new Fixture();
        // Warmup
        for (int w = 0; w < 2; w++) {
            runIndexedPipeline(f);
        }

        int runs = 5;
        long allocBefore = threadAllocatedBytes();
        long startNs = System.nanoTime();
        for (int r = 0; r < runs; r++) {
            runIndexedPipeline(f);
        }
        long elapsedNs = System.nanoTime() - startNs;
        long allocAfter = threadAllocatedBytes();

        double avgMs = (elapsedNs / 1_000_000.0) / runs;
        double avgAllocMb = (allocBefore >= 0 && allocAfter >= 0)
                ? ((allocAfter - allocBefore) / (1024.0 * 1024.0)) / runs
                : -1.0;
        System.out.printf("BENCHMARK_INDEXED: avg=%.2f ms, avgAlloc=%.2f MB (runs=%d)%n",
                avgMs, avgAllocMb, runs);
        assertTrue(avgMs >= 0);

        // Verify exact output equivalence against legacy single-call entry points on the 10k fixture
        NuvioProgress.SyncIndex idx = NuvioProgress.index(f.progressRows, f.watchedRows, NOW);
        JSONObject idxMovies = NuvioViewing.update(new JSONObject(), idx, Collections.emptyMap(), TODAY);
        JSONObject idxFull = NuvioViewing.updateSeries(idxMovies, idx, f.metaMap, TODAY);
        JSONObject legMovies = NuvioViewing.update(new JSONObject(), f.watchedRows, Collections.emptyMap(), TODAY);
        JSONObject legFull = NuvioViewing.update(legMovies, f.watchedRows, f.metaMap, TODAY);
        assertEquals(legMovies.toString(), idxMovies.toString());
        assertEquals(legFull.toString(), idxFull.toString());
        assertEquals(
                NuvioProgress.json(NuvioProgress.build(f.progressRows, f.watchedRows, f.libMap, f.metaMap, false, NOW)).toString(),
                NuvioProgress.json(NuvioProgress.build(idx, f.libMap, f.metaMap, false, NOW)).toString());
        assertEquals(
                NuvioProgress.json(NuvioProgress.build(f.progressRows, f.watchedRows, f.libMap, f.metaMap, true, NOW)).toString(),
                NuvioProgress.json(NuvioProgress.build(idx, f.libMap, f.metaMap, true, NOW)).toString());
    }

    private static void runIndexedPipeline(Fixture f) throws Exception {
        NuvioProgress.SyncIndex syncIndex = NuvioProgress.index(f.progressRows, f.watchedRows, NOW);
        JSONObject movieViewing = NuvioViewing.update(new JSONObject(), syncIndex, Collections.emptyMap(), TODAY);
        List<NuvioProgress.Lookup> lookups = NuvioProgress.lookups(syncIndex, f.libMap);
        List<NuvioProgress.Item> watching = NuvioProgress.build(syncIndex, f.libMap, f.metaMap, false, NOW);
        List<NuvioProgress.Item> upcoming = NuvioProgress.build(syncIndex, f.libMap, f.metaMap, true, NOW);
        JSONObject nextViewing = NuvioViewing.updateSeries(movieViewing, syncIndex, f.metaMap, TODAY);
        assertEquals(NuvioProgress.MAX_LOOKUPS, lookups.size());
        assertFalse(watching.isEmpty());
        assertEquals(8, upcoming.size());
        assertFalse(NuvioViewing.movieIds(nextViewing).isEmpty());
    }

    private static long threadAllocatedBytes() {
        try {
            Class<?> mf = Class.forName("java.lang.management.ManagementFactory");
            Object bean = mf.getMethod("getThreadMXBean").invoke(null);
            Class<?> sunBean = Class.forName("com.sun.management.ThreadMXBean");
            Method m = sunBean.getMethod("getThreadAllocatedBytes", long.class);
            return (Long) m.invoke(bean, Thread.currentThread().getId());
        } catch (Throwable ignored) {
            return -1L;
        }
    }
}
