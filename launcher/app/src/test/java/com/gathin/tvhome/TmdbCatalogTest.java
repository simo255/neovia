package com.gathin.tvhome;

import org.json.JSONObject;
import org.json.JSONArray;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import java.io.File;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.Assert.*;

public class TmdbCatalogTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    @Test public void bearerTokenCannotBeRedirectedToPrivateOrUntrustedEndpoints() {
        assertTrue(CatalogEndpoint.tmdbApi(URI.create("https://api.themoviedb.org/3/discover/tv?page=1")));
        for (String url : new String[]{"https://www.strem.io/trakt/addon/example/", "http://api.themoviedb.org/3/discover/tv",
                "https://api.themoviedb.org.evil.test/3/discover/tv", "https://user@api.themoviedb.org/3/discover/tv",
                "https://api.themoviedb.org:443/3/discover/tv", "https://api.themoviedb.org/3/discover/tv#private",
                "https://api.themoviedb.org/3/account/1"}) assertFalse(url, CatalogEndpoint.tmdbApi(URI.create(url)));
    }
    @Test public void discoveryQueriesApplyDatesAndVoteFloorWithoutSendingWatchHistoryOrCredentialsInTheUrl() {
        String url = TmdbCatalog.discover("tv", LocalDate.of(2027, 1, 2), "fr-CA").toString();
        assertTrue(url.contains("first_air_date.gte=2025-01-01")); assertTrue(url.contains("first_air_date.lte=2027-01-02"));
        assertTrue(url.contains("vote_count.gte=10")); assertFalse(url.contains("api_key"));
        assertFalse(url.contains("watched")); assertFalse(url.contains("history"));
    }
    @Test public void imdbMappingIsRequiredAndTmdbScoresAreNeverMislabelledAsImdbRatings() throws Exception {
        JSONObject details = new JSONObject().put("name", "Example").put("first_air_date", "2026-01-02")
                .put("external_ids", new JSONObject().put("imdb_id", "tt123"))
                .put("poster_path", "/test-poster.jpg").put("vote_average", 8.5)
                .put("genres", new JSONArray().put(new JSONObject().put("name", "Drama")));
        CatalogItem item = TmdbCatalog.fromDetails("series", details);
        assertEquals("tt123", item.id); assertEquals("2026", item.year); assertEquals("TMDb", item.provider);
        assertEquals("Drama", item.genres); assertEquals("", item.rating);
        assertTrue(item.poster.startsWith("https://image.tmdb.org/"));
        details.remove("external_ids"); assertNull(TmdbCatalog.fromDetails("series", details));
    }
    @Test public void malformedTokensAndArtworkCannotInjectHeadersOrChangeArtworkHosts() throws Exception {
        assertFalse(TmdbCatalog.validToken("token\r\nHeader: value")); assertFalse(TmdbCatalog.validToken(""));
        JSONObject data = new JSONObject().put("title", "Movie").put("release_date", "2025-12-01")
                .put("imdb_id", "tt123").put("poster_path", "//evil.test/track.jpg");
        assertEquals("", TmdbCatalog.fromDetails("movie", data).poster);
    }

    @Test public void parallelDetailFetchPreservesDiscoverOrderAndTrimsCacheOnlyAfterCompletion() throws Exception {
        File cacheDir = temp.newFolder("tmdb-cache");
        // Seed 305 stale dummy files so trimCache() will delete the oldest entries down to 300.
        long baseTime = System.currentTimeMillis() - 10_000_000L;
        for (int i = 0; i < 305; i++) {
            File dummy = new File(cacheDir, "old-" + i + ".json");
            Files.write(dummy.toPath(), "{}".getBytes(StandardCharsets.UTF_8));
            dummy.setLastModified(baseTime + i * 1000L);
        }

        // Pre-cache item at discover index 2 (tmdb id 1002) to ensure cached entries avoid network calls.
        String lang = TmdbCatalog.requestLanguage();
        CatalogItem cachedItem = new CatalogItem(new JSONObject()
                .put("id", "tt1002").put("type", "movie").put("name", "Cached Movie 2")
                .put("year", "2026").put("released", "2026-03-02T00:00:00Z").put("provider", "TMDb"));
        File cachedFile = new File(cacheDir, "movie-1002-" + lang + ".json");
        Files.write(cachedFile.toPath(), cachedItem.json().toString().getBytes(StandardCharsets.UTF_8));

        AtomicBoolean trimmedDuringFetch = new AtomicBoolean(false);
        AtomicInteger cachedIdFetched = new AtomicInteger(0);
        AtomicInteger activeFetches = new AtomicInteger(0);
        AtomicInteger maxConcurrent = new AtomicInteger(0);

        String token = "1234567890123456789012345";
        TmdbCatalog catalog = new TmdbCatalog(token, cacheDir, uri -> {
            String path = uri.getPath();
            if (path.contains("/discover/")) {
                JSONArray results = new JSONArray();
                for (int i = 0; i < 10; i++) results.put(new JSONObject().put("id", 1000 + i));
                return new JSONObject().put("results", results);
            }
            int id = Integer.parseInt(path.substring(path.lastIndexOf('/') + 1));
            int index = id - 1000;
            if (id == 1002) cachedIdFetched.incrementAndGet();

            int current = activeFetches.incrementAndGet();
            maxConcurrent.accumulateAndGet(current, Math::max);
            try {
                // Reverse completion order: earlier discover indices take longer than later ones.
                Thread.sleep((10 - index) * 20L);
                // Verify trimCache() has NOT run while detail fetches are still executing.
                File[] files = cacheDir.listFiles();
                if (files != null && files.length <= 300) trimmedDuringFetch.set(true);
            } finally {
                activeFetches.decrementAndGet();
            }
            return new JSONObject()
                    .put("title", "Movie " + index)
                    .put("release_date", "2026-03-01")
                    .put("imdb_id", "tt" + id);
        });

        ExecutorService pool = Executors.newFixedThreadPool(CatalogFetcher.FETCH_POOL_SIZE);
        try {
            List<CatalogItem> items = catalog.items("movie", LocalDate.of(2026, 6, 15), pool);
            assertEquals(10, items.size());
            for (int i = 0; i < 10; i++) {
                assertEquals("Discover order must be preserved at index " + i, "tt" + (1000 + i), items.get(i).id);
            }
            assertEquals("Cached item should not trigger a network fetch", 0, cachedIdFetched.get());
            assertTrue("Detail requests should run concurrently, maxConcurrent=" + maxConcurrent.get(), maxConcurrent.get() >= 2);
            assertFalse("trimCache() must not run before detail fetches complete", trimmedDuringFetch.get());
            File[] remaining = cacheDir.listFiles();
            assertNotNull(remaining);
            assertEquals("trimCache() should trim cache directory to 300 files after completion", 300, remaining.length);
        } finally {
            pool.shutdownNow();
        }
    }
}
