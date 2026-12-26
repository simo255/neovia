package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class CatalogFetcherTest {
    @Test(timeout = 5000) public void trendingCancelsStalledRequestsAtDeadline() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            CatalogFetcher.fetchTrending(pool, (type, path) -> {
                new java.util.concurrent.CountDownLatch(1).await();
                return new JSONArray();
            }, () -> false, 100);
            org.junit.Assert.fail("Expected deadline");
        } catch (java.util.concurrent.TimeoutException expected) {
            pool.shutdown();
            org.junit.Assert.assertTrue(pool.awaitTermination(2, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static CatalogFetcher.Clock monotonicClock() {
        return () -> TimeUnit.NANOSECONDS.toMillis(System.nanoTime());
    }

    private static JSONObject manifestJson(String name, List<String> movieCatalogs, List<String> seriesCatalogs) throws Exception {
        JSONArray catalogs = new JSONArray();
        for (String id : movieCatalogs) catalogs.put(new JSONObject().put("type", "movie").put("id", id));
        for (String id : seriesCatalogs) catalogs.put(new JSONObject().put("type", "series").put("id", id));
        return new JSONObject().put("name", name).put("catalogs", catalogs);
    }

    private static JSONObject metasResponse(String type, List<JSONObject> items) throws Exception {
        JSONArray metas = new JSONArray();
        for (JSONObject item : items) {
            JSONObject copy = new JSONObject(item.toString());
            copy.put("type", type);
            metas.put(copy);
        }
        return new JSONObject().put("metas", metas);
    }

    private static JSONObject meta(String id, String name, String provider) throws Exception {
        JSONObject obj = new JSONObject().put("id", id).put("name", name).put("year", "2026").put("released", "2026-02-01T00:00:00Z");
        if (provider != null && !provider.isEmpty()) obj.put("provider", provider);
        return obj;
    }

    /** Reference sequential implementation matching the original pre-parallelization behavior. */
    @SuppressWarnings("unchecked")
    private static List<CatalogItem>[] sequentialFetchNuvioAddons(List<String> bases, CatalogFetcher.AddonJsonClient client) throws Exception {
        List<CatalogItem> movies = new ArrayList<>();
        List<CatalogItem> shows = new ArrayList<>();
        int succeeded = 0;
        Exception lastError = null;
        for (String base : bases) {
            try {
                JSONObject manifest = new JSONObject(client.get(base + "manifest.json", 512_000));
                String addonName = manifest.optString("name", "").trim();
                for (String type : new String[]{"movie", "series"}) {
                    for (String catalogId : NuvioAddons.catalogs(manifest, type)) {
                        try {
                            JSONObject response = new JSONObject(client.get(
                                    base + "catalog/" + type + "/" + catalogId + ".json", 2_000_000));
                            List<CatalogItem> parsed = CatalogItem.parse(CatalogItem.metas(response), type, false, Collections.emptySet());
                            if (!addonName.isEmpty()) {
                                List<CatalogItem> labeled = new ArrayList<>(parsed.size());
                                for (CatalogItem item : parsed) {
                                    if (item.provider.isEmpty()) {
                                        labeled.add(new CatalogItem(item.json().put("provider", addonName)));
                                    } else {
                                        labeled.add(item);
                                    }
                                }
                                parsed = labeled;
                            }
                            if ("movie".equals(type)) movies = NuvioAddons.merge(movies, parsed, NuvioAddons.MAX_ITEMS_PER_TYPE);
                            else shows = NuvioAddons.merge(shows, parsed, NuvioAddons.MAX_ITEMS_PER_TYPE);
                            succeeded++;
                        } catch (Exception e) { lastError = e; }
                    }
                }
            } catch (Exception e) { lastError = e; }
        }
        if (succeeded == 0 && lastError != null) throw lastError;
        return new List[]{movies, shows};
    }

    private static List<String> signature(List<CatalogItem> items) {
        List<String> sig = new ArrayList<>(items.size());
        for (CatalogItem item : items) sig.add(item.type + ":" + item.id + ":" + item.name + ":" + item.provider);
        return sig;
    }

    @Test
    public void parallelAddonFetchMatchesSequentialMergeEvenWhenLaterAddonsFinishFirst() throws Exception {
        List<String> bases = Arrays.asList(
                "https://addon0.example/",
                "https://addon1.example/",
                "https://addon2.example/",
                "https://addon3.example/");
        Map<String, String> responses = new HashMap<>();
        Map<String, Long> delaysMs = new HashMap<>();

        for (int a = 0; a < bases.size(); a++) {
            String base = bases.get(a);
            long addonDelay = (bases.size() - a) * 40L; // Earlier addons finish much later than later addons.
            responses.put(base + "manifest.json",
                    manifestJson("Addon-" + a, Arrays.asList("catA", "catB"), Arrays.asList("showA", "showB")).toString());
            delaysMs.put(base + "manifest.json", addonDelay);

            // Include overlapping IDs across addons and catalogs to verify deduplication & provider attribution,
            // plus enough items (>120 total) to exercise NuvioAddons.MAX_ITEMS_PER_TYPE cap.
            List<JSONObject> movieA = new ArrayList<>();
            List<JSONObject> movieB = new ArrayList<>();
            List<JSONObject> showA = new ArrayList<>();
            List<JSONObject> showB = new ArrayList<>();
            movieA.add(meta("tt999001", "Shared Movie " + a, "")); // Addon-0 must win attribution
            movieA.add(meta("tt999002", "PreLabeled " + a, "ExplicitProvider-" + a));
            showA.add(meta("tt888001", "Shared Show " + a, ""));
            for (int i = 0; i < 20; i++) {
                movieA.add(meta("tt" + (100000 + a * 100 + i), "M-A-" + a + "-" + i, ""));
                movieB.add(meta("tt" + (200000 + a * 100 + i), "M-B-" + a + "-" + i, ""));
                showA.add(meta("tt" + (300000 + a * 100 + i), "S-A-" + a + "-" + i, ""));
                showB.add(meta("tt" + (400000 + a * 100 + i), "S-B-" + a + "-" + i, ""));
            }
            responses.put(base + "catalog/movie/catA.json", metasResponse("movie", movieA).toString());
            responses.put(base + "catalog/movie/catB.json", metasResponse("movie", movieB).toString());
            responses.put(base + "catalog/series/showA.json", metasResponse("series", showA).toString());
            responses.put(base + "catalog/series/showB.json", metasResponse("series", showB).toString());

            // Invert catalog completion order within each addon too (catB finishes before catA).
            delaysMs.put(base + "catalog/movie/catA.json", addonDelay + 30L);
            delaysMs.put(base + "catalog/movie/catB.json", 5L);
            delaysMs.put(base + "catalog/series/showA.json", addonDelay + 30L);
            delaysMs.put(base + "catalog/series/showB.json", 5L);
        }

        CatalogFetcher.AddonJsonClient fastClient = (url, maxBytes) -> responses.get(url);
        CatalogFetcher.AddonJsonClient delayedClient = (url, maxBytes) -> {
            long delay = delaysMs.getOrDefault(url, 0L);
            if (delay > 0) Thread.sleep(delay);
            return responses.get(url);
        };

        List<CatalogItem>[] expected = sequentialFetchNuvioAddons(bases, fastClient);

        ExecutorService pool = Executors.newFixedThreadPool(CatalogFetcher.FETCH_POOL_SIZE);
        try {
            List<CatalogItem>[] actual = CatalogFetcher.fetchNuvioAddons(
                    bases, pool, delayedClient, () -> false, monotonicClock(), 10_000L);
            assertEquals(NuvioAddons.MAX_ITEMS_PER_TYPE, expected[0].size());
            assertEquals(NuvioAddons.MAX_ITEMS_PER_TYPE, expected[1].size());
            assertEquals(signature(expected[0]), signature(actual[0]));
            assertEquals(signature(expected[1]), signature(actual[1]));
            assertEquals("Addon-0", actual[0].get(0).provider);
            assertEquals("ExplicitProvider-0", actual[0].get(1).provider);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void stalledAddonDoesNotStarveHealthyAddonsAndCancelsInFlightWork() throws Exception {
        List<String> bases = Arrays.asList(
                "https://stalled.example/",
                "https://healthy1.example/",
                "https://healthy2.example/");
        CountDownLatch stalledInterrupted = new CountDownLatch(1);

        CatalogFetcher.AddonJsonClient client = (url, maxBytes) -> {
            if (url.startsWith("https://stalled.example/")) {
                try {
                    Thread.sleep(30_000L);
                } catch (InterruptedException e) {
                    stalledInterrupted.countDown();
                    throw e;
                }
                return manifestJson("Stalled", Collections.singletonList("top"), Collections.emptyList()).toString();
            }
            if (url.endsWith("manifest.json")) {
                String name = url.contains("healthy1") ? "Healthy1" : "Healthy2";
                return manifestJson(name, Collections.singletonList("top"), Collections.singletonList("shows")).toString();
            }
            if (url.contains("/movie/")) {
                String id = url.contains("healthy1") ? "tt1001" : "tt1002";
                return metasResponse("movie", Collections.singletonList(meta(id, "Movie " + id, ""))).toString();
            }
            String id = url.contains("healthy1") ? "tt2001" : "tt2002";
            return metasResponse("series", Collections.singletonList(meta(id, "Show " + id, ""))).toString();
        };

        ExecutorService pool = Executors.newFixedThreadPool(CatalogFetcher.FETCH_POOL_SIZE);
        try {
            long startMs = System.nanoTime() / 1_000_000L;
            List<CatalogItem>[] result = CatalogFetcher.fetchNuvioAddons(
                    bases, pool, client, () -> false, monotonicClock(), 350L);
            long elapsedMs = System.nanoTime() / 1_000_000L - startMs;

            assertEquals(2, result[0].size());
            assertEquals("tt1001", result[0].get(0).id);
            assertEquals("tt1002", result[0].get(1).id);
            assertEquals(2, result[1].size());
            assertEquals("tt2001", result[1].get(0).id);
            assertEquals("tt2002", result[1].get(1).id);
            assertTrue("Should complete near deadline rather than waiting for stalled addon: " + elapsedMs + "ms",
                    elapsedMs < 2_000L);
            assertTrue("Stalled addon future should be interrupted on deadline",
                    stalledInterrupted.await(1, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void closingOrCancellingAbortsInFlightFuturesPromptly() throws Exception {
        List<String> bases = Arrays.asList("https://slow1.example/", "https://slow2.example/", "https://slow3.example/");
        CountDownLatch allStarted = new CountDownLatch(bases.size());
        CountDownLatch allCancelled = new CountDownLatch(bases.size());
        AtomicBoolean closed = new AtomicBoolean(false);

        CatalogFetcher.AddonJsonClient client = (url, maxBytes) -> {
            allStarted.countDown();
            try {
                Thread.sleep(30_000L);
            } catch (InterruptedException e) {
                allCancelled.countDown();
                throw e;
            }
            return "{}";
        };

        ExecutorService coordinator = Executors.newSingleThreadExecutor();
        ExecutorService fetchPool = Executors.newFixedThreadPool(CatalogFetcher.FETCH_POOL_SIZE);
        try {
            Future<List<CatalogItem>[]> job = coordinator.submit(() -> CatalogFetcher.fetchNuvioAddons(
                    bases, fetchPool, client, () -> closed.get() || Thread.currentThread().isInterrupted(),
                    monotonicClock(), 60_000L));

            assertTrue("All manifest requests should start concurrently", allStarted.await(2, TimeUnit.SECONDS));
            long cancelStart = System.nanoTime();
            closed.set(true);
            coordinator.shutdownNow();
            fetchPool.shutdownNow();

            assertTrue("All in-flight futures should be cancelled promptly", allCancelled.await(2, TimeUnit.SECONDS));
            long cancelElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - cancelStart);
            assertTrue("Cancellation should be prompt, took " + cancelElapsedMs + "ms", cancelElapsedMs < 1_000L);
            try {
                job.get(2, TimeUnit.SECONDS);
                fail("Expected interruption/cancellation");
            } catch (Exception expected) {
                // Expected ExecutionException(InterruptedException) or CancellationException
            }
        } finally {
            coordinator.shutdownNow();
            fetchPool.shutdownNow();
        }
    }

    @Test
    public void enhancedCinemetaParallelFetchPreservesPathIndexOrderBeforeMerge() throws Exception {
        List<String> moviePaths = CinemetaDiscovery.paths("movie", 2026, 297);
        List<String> seriesPaths = CinemetaDiscovery.paths("series", 2026, 297);

        Map<String, JSONArray> movieResponses = new HashMap<>();
        Map<String, JSONArray> seriesResponses = new HashMap<>();
        List<List<CatalogItem>> expectedMoviePages = new ArrayList<>();
        List<List<CatalogItem>> expectedSeriesPages = new ArrayList<>();

        for (int i = 0; i < moviePaths.size(); i++) {
            JSONArray metas = new JSONArray()
                    .put(meta("tt" + (5000 + i), "MoviePage" + i + "-A", "").put("type", "movie"))
                    .put(meta("tt" + (6000 + i), "MoviePage" + i + "-B", "").put("type", "movie"));
            movieResponses.put(moviePaths.get(i), metas);
            expectedMoviePages.add(CatalogItem.parse(metas, "movie", false, Collections.emptySet()));
        }
        for (int i = 0; i < seriesPaths.size(); i++) {
            JSONArray metas = new JSONArray()
                    .put(meta("tt" + (7000 + i), "SeriesPage" + i + "-A", "").put("type", "series"))
                    .put(meta("tt" + (8000 + i), "SeriesPage" + i + "-B", "").put("type", "series"));
            seriesResponses.put(seriesPaths.get(i), metas);
            expectedSeriesPages.add(CatalogItem.parse(metas, "series", false, Collections.emptySet()));
        }

        CatalogFetcher.CatalogClient client = (type, path) -> {
            List<String> paths = "movie".equals(type) ? moviePaths : seriesPaths;
            int index = paths.indexOf(path);
            // Reverse completion order: earlier indices sleep longer so later pages finish first.
            Thread.sleep((paths.size() - index) * 20L);
            return "movie".equals(type) ? movieResponses.get(path) : seriesResponses.get(path);
        };

        ExecutorService pool = Executors.newFixedThreadPool(CatalogFetcher.FETCH_POOL_SIZE);
        try {
            List<CatalogItem>[] actual = CatalogFetcher.fetchEnhancedRecent(
                    moviePaths, Collections.emptyList(),
                    seriesPaths, Collections.emptyList(),
                    pool, client, () -> false, monotonicClock(), 10_000L);

            List<CatalogItem> expectedMovies = CinemetaDiscovery.retain(CinemetaDiscovery.merge(expectedMoviePages), Collections.emptyList());
            List<CatalogItem> expectedSeries = CinemetaDiscovery.retain(CinemetaDiscovery.merge(expectedSeriesPages), Collections.emptyList());

            assertEquals(signature(expectedMovies), signature(actual[0]));
            assertEquals(signature(expectedSeries), signature(actual[1]));
            assertEquals("tt5000", actual[0].get(0).id);
            assertEquals("tt5001", actual[0].get(1).id);
            assertEquals("tt7000", actual[1].get(0).id);
            assertEquals("tt7001", actual[1].get(1).id);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void trendingDoesNotWaitBehindActiveRecentRefreshAndNoPoolDeadlockOccurs() throws Exception {
        ExecutorService coordinator = Executors.newFixedThreadPool(CatalogFetcher.COORDINATOR_POOL_SIZE);
        ExecutorService fetchPool = Executors.newFixedThreadPool(CatalogFetcher.FETCH_POOL_SIZE);
        CountDownLatch recentStarted = new CountDownLatch(1);
        CountDownLatch releaseRecent = new CountDownLatch(1);
        try {
            CatalogFetcher.CatalogClient slowRecentClient = (type, path) -> {
                recentStarted.countDown();
                releaseRecent.await(5, TimeUnit.SECONDS);
                return new JSONArray().put(meta("tt" + ("movie".equals(type) ? "111" : "222"), "Recent", "").put("type", type));
            };
            CatalogFetcher.CatalogClient fastTrendingClient = (type, path) -> {
                Thread.sleep(30L);
                return new JSONArray().put(meta("tt" + ("movie".equals(type) ? "333" : "444"), "Trending", "").put("type", type));
            };

            Future<List<CatalogItem>[]> recentFuture = coordinator.submit(() -> CatalogFetcher.fetchEnhancedRecent(
                    Collections.singletonList("year/genre=2026"), Collections.emptyList(),
                    Collections.singletonList("year/genre=2026"), Collections.emptyList(),
                    fetchPool, slowRecentClient, () -> false, monotonicClock(), 10_000L));

            assertTrue(recentStarted.await(2, TimeUnit.SECONDS));

            long trendingStart = System.nanoTime();
            Future<List<CatalogItem>[]> trendingFuture = coordinator.submit(() ->
                    CatalogFetcher.fetchTrending(fetchPool, fastTrendingClient, () -> false));

            List<CatalogItem>[] trending = trendingFuture.get(2, TimeUnit.SECONDS);
            long trendingElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - trendingStart);

            assertEquals("tt333", trending[0].get(0).id);
            assertEquals("tt444", trending[1].get(0).id);
            assertFalse("RECENT should still be running while TRENDING already finished", recentFuture.isDone());
            assertTrue("TRENDING should finish promptly without waiting for RECENT: " + trendingElapsedMs + "ms",
                    trendingElapsedMs < 1_000L);

            releaseRecent.countDown();
            List<CatalogItem>[] recent = recentFuture.get(2, TimeUnit.SECONDS);
            assertEquals("tt111", recent[0].get(0).id);
            assertEquals("tt222", recent[1].get(0).id);
        } finally {
            releaseRecent.countDown();
            coordinator.shutdownNow();
            fetchPool.shutdownNow();
        }
    }

    @Test
    public void basicRecentFetchesCinemetaYearsAndTmdbConcurrentlyWithoutDeadlock() throws Exception {
        LocalDate today = LocalDate.of(2026, 6, 15);
        File tmdbDir = temp.newFolder("tmdb-basic");
        String token = "1234567890123456789012345";
        AtomicInteger tmdbCalls = new AtomicInteger();

        TmdbCatalog tmdb = new TmdbCatalog(token, tmdbDir, uri -> {
            tmdbCalls.incrementAndGet();
            Thread.sleep(40L);
            String path = uri.getPath();
            if (path.contains("/discover/")) {
                return new JSONObject().put("results", new JSONArray()
                        .put(new JSONObject().put("id", 101))
                        .put(new JSONObject().put("id", 102)));
            }
            boolean isTv = path.contains("/tv/");
            String id = path.endsWith("/101") ? (isTv ? "tt9101" : "tt8101") : (isTv ? "tt9102" : "tt8102");
            String date = path.endsWith("/101") ? "2026-06-10" : "2026-06-09";
            JSONObject detail = new JSONObject()
                    .put("external_ids", new JSONObject().put("imdb_id", id));
            if (isTv) detail.put("name", "TV " + id).put("first_air_date", date);
            else detail.put("title", "Movie " + id).put("release_date", date);
            return detail;
        });

        CatalogFetcher.CatalogClient cinemeta = (type, path) -> {
            Thread.sleep(40L);
            String year = path.substring(path.indexOf('=') + 1);
            String id = ("movie".equals(type) ? "tt1" : "tt2") + year;
            return new JSONArray().put(new JSONObject()
                    .put("id", id)
                    .put("type", type)
                    .put("name", "Cinemeta " + year)
                    .put("year", year)
                    .put("released", year + "-05-01T00:00:00Z"));
        };

        ExecutorService pool = Executors.newFixedThreadPool(CatalogFetcher.FETCH_POOL_SIZE);
        try {
            List<CatalogItem>[] result = CatalogFetcher.fetchBasicRecent(
                    today, pool, cinemeta, tmdb, () -> false, monotonicClock());
            assertEquals(5, result[0].size());
            assertEquals(5, result[1].size());
            assertEquals("tt8101", result[0].get(0).id);
            assertEquals("tt9101", result[1].get(0).id);
            assertEquals(6, tmdbCalls.get()); // 2 discover + 4 details
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void microBenchmarkConfirmsMultiFoldLatencyReductionOverSequentialLoop() throws Exception {
        // 6 addons x 5 requests each (1 manifest + 2 movie catalogs + 2 series catalogs) = 30 requests at 100 ms each.
        // Plus 1 slow addon (450 ms per request) to mirror real-world tail latency.
        List<String> bases = new ArrayList<>();
        Map<String, String> responses = new HashMap<>();
        for (int a = 0; a < NuvioAddons.MAX_ADDONS; a++) {
            String base = "https://bench" + a + ".example/";
            bases.add(base);
            responses.put(base + "manifest.json",
                    manifestJson("Bench-" + a, Arrays.asList("m1", "m2"), Arrays.asList("s1", "s2")).toString());
            responses.put(base + "catalog/movie/m1.json",
                    metasResponse("movie", Collections.singletonList(meta("tt" + (1000 + a * 10 + 1), "M1-" + a, ""))).toString());
            responses.put(base + "catalog/movie/m2.json",
                    metasResponse("movie", Collections.singletonList(meta("tt" + (1000 + a * 10 + 2), "M2-" + a, ""))).toString());
            responses.put(base + "catalog/series/s1.json",
                    metasResponse("series", Collections.singletonList(meta("tt" + (2000 + a * 10 + 1), "S1-" + a, ""))).toString());
            responses.put(base + "catalog/series/s2.json",
                    metasResponse("series", Collections.singletonList(meta("tt" + (2000 + a * 10 + 2), "S2-" + a, ""))).toString());
        }

        CatalogFetcher.AddonJsonClient benchmarkClient = (url, maxBytes) -> {
            long delayMs = url.startsWith("https://bench0.example/") ? 180L : 80L;
            Thread.sleep(delayMs);
            return responses.get(url);
        };

        long seqStart = System.nanoTime();
        List<CatalogItem>[] seqResult = sequentialFetchNuvioAddons(bases, benchmarkClient);
        long seqMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - seqStart);

        ExecutorService pool = Executors.newFixedThreadPool(CatalogFetcher.FETCH_POOL_SIZE);
        long parMs;
        List<CatalogItem>[] parResult;
        try {
            long parStart = System.nanoTime();
            parResult = CatalogFetcher.fetchNuvioAddons(
                    bases, pool, benchmarkClient, () -> false, monotonicClock(), 60_000L);
            parMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - parStart);
        } finally {
            pool.shutdownNow();
        }

        double speedup = (double) seqMs / Math.max(1L, parMs);
        System.out.println("CatalogFetcher benchmark: sequential=" + seqMs + "ms, parallel=" + parMs
                + "ms, speedup=" + String.format(java.util.Locale.US, "%.2fx", speedup));

        assertEquals(signature(seqResult[0]), signature(parResult[0]));
        assertEquals(signature(seqResult[1]), signature(parResult[1]));
        // 30 requests (5*180ms + 25*80ms = 2900ms sequential) vs ~6-thread pool (~550-750ms parallel) -> >= 3.0x speedup.
        assertTrue("Expected multi-fold speedup (>= 3.0x), got sequential=" + seqMs + "ms, parallel=" + parMs + "ms",
                speedup >= 3.0);
    }
}
