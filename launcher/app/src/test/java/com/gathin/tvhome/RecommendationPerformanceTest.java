package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import static org.junit.Assert.*;

public class RecommendationPerformanceTest {
    private static final String[] GENRES = {
            "Crime", "Drama", "Comedy", "Sci-Fi", "Thriller", "Mystery", "Action", "Adventure"
    };

    private static JSONObject itemJson(String id, String type, String genre, String provider, String released) throws Exception {
        return new JSONObject()
                .put("id", id)
                .put("type", type)
                .put("name", "Title " + id)
                .put("year", released.substring(0, 4))
                .put("released", released)
                .put("provider", provider)
                .put("genres", new JSONArray().put(genre))
                .put("cast", new JSONArray().put("Actor " + genre))
                .put("directors", new JSONArray().put("Director " + genre));
    }

    private static CatalogItem item(String id, String type, String genre, String provider, String released) throws Exception {
        return new CatalogItem(itemJson(id, type, genre, provider, released));
    }

    private static JSONObject seriesViewing(String id, String genre, int seasonCount, int watched, String status, long timestampKey, boolean isReviewed) throws Exception {
        JSONArray seasons = new JSONArray();
        for (int s = 1; s <= seasonCount; s++) {
            seasons.put(SeasonViewingTest.season(s, 10, watched, status));
        }
        JSONObject obj = new JSONObject()
                .put("id", id)
                .put("type", "series")
                .put("name", "Show " + id)
                .put("genres", new JSONArray().put(genre))
                .put("cast", new JSONArray().put("Cast " + genre))
                .put("directors", new JSONArray().put("Dir " + genre))
                .put("seasons", seasons);
        obj.put(isReviewed ? "reviewed_at" : "updated_at", timestampKey);
        return obj;
    }

    @Test
    public void refreshingOneFeedPreservesRankedTasteAndOtherFeedCaches() throws Exception {
        String todayStr = LocalDate.now().minusDays(5).toString();
        JSONArray completed = new JSONArray().put(itemJson("tt9001", "movie", "Crime", "", todayStr).put("completed", true));
        JSONArray reviewed = new JSONArray().put(seriesViewing("tt8001", "Crime", 2, 10, "watched", 1000L, true));
        JSONArray positives = new JSONArray().put(itemJson("tt9002", "movie", "Drama", "", todayStr));
        RecommendationFeedback feedback = new RecommendationFeedback(new JSONArray()
                .put(itemJson("tt9003", "movie", "Thriller", "", todayStr).put("decision", RecommendationTaste.MORE)));

        RecommendationRepository repo = new RecommendationRepository(
                completed, reviewed, positives, Collections.singleton("tt9002"), true, true, feedback);

        List<CatalogItem> nuvioMovies = Arrays.asList(
                item("tt101", "movie", "Comedy", "Watchly", todayStr),
                item("tt102", "movie", "Crime", "Watchly", todayStr));
        List<CatalogItem> nuvioShows = Arrays.asList(
                item("tt201", "series", "Crime", "Watchly", todayStr));
        List<CatalogItem> recentMovies = Arrays.asList(
                item("tt301", "movie", "Drama", "Cinemeta", todayStr),
                item("tt302", "movie", "Crime", "TMDb", todayStr));
        List<CatalogItem> recentShows = Arrays.asList(
                item("tt401", "series", "Comedy", "Cinemeta", todayStr));
        List<CatalogItem> trendingMovies = Arrays.asList(
                item("tt501", "movie", "Action", "Cinemeta", todayStr));
        List<CatalogItem> trendingShows = Arrays.asList(
                item("tt601", "series", "Action", "Cinemeta", todayStr));

        repo.applyRefreshedFeed(RecommendationRepository.NUVIO_CATALOGS, nuvioMovies, nuvioShows, false, 100L, 100L);
        repo.applyRefreshedFeed(RecommendationRepository.RECENT, recentMovies, recentShows, true, 100L, 100L);
        repo.applyRefreshedFeed(RecommendationRepository.TRENDING, trendingMovies, trendingShows, false, 100L, 100L);

        RecommendationRepository.Feed fNuvio1 = repo.feed(RecommendationRepository.NUVIO_CATALOGS, false);
        RecommendationRepository.Feed fRecent1 = repo.feed(RecommendationRepository.RECENT, false);
        RecommendationRepository.Feed fTrending1 = repo.feed(RecommendationRepository.TRENDING, false);

        RecommendationTaste initialTaste = repo.cachedTaste();
        assertNotNull(initialTaste);
        assertEquals(1, repo.tasteRebuildCount);
        assertEquals(1, repo.viewingMergeCount);
        assertEquals(1, repo.storedFeed(RecommendationRepository.NUVIO_CATALOGS).movieRanking.rankCount);
        assertEquals(0, repo.storedFeed(RecommendationRepository.NUVIO_CATALOGS).showRanking.rankCount);
        assertEquals(1, repo.storedFeed(RecommendationRepository.RECENT).movieRanking.rankCount);
        assertEquals(1, repo.storedFeed(RecommendationRepository.TRENDING).movieRanking.rankCount);

        // Refresh NUVIO_CATALOGS with new items: rankedTaste and other feeds' caches must remain intact.
        List<CatalogItem> nuvioMovies2 = Arrays.asList(
                item("tt103", "movie", "Crime", "Watchly", todayStr),
                item("tt104", "movie", "Comedy", "Watchly", todayStr));
        repo.applyRefreshedFeed(RecommendationRepository.NUVIO_CATALOGS, nuvioMovies2, nuvioShows, false, 200L, 200L);

        assertSame(initialTaste, repo.cachedTaste());
        assertEquals(1, repo.tasteRebuildCount);

        RecommendationRepository.Feed fNuvio2 = repo.feed(RecommendationRepository.NUVIO_CATALOGS, false);
        RecommendationRepository.Feed fRecent2 = repo.feed(RecommendationRepository.RECENT, false);
        RecommendationRepository.Feed fTrending2 = repo.feed(RecommendationRepository.TRENDING, false);

        assertSame(initialTaste, repo.cachedTaste());
        assertEquals(1, repo.tasteRebuildCount);
        assertEquals(2, repo.storedFeed(RecommendationRepository.NUVIO_CATALOGS).movieRanking.rankCount);
        assertEquals(0, repo.storedFeed(RecommendationRepository.NUVIO_CATALOGS).showRanking.rankCount);
        assertEquals(1, repo.storedFeed(RecommendationRepository.RECENT).movieRanking.rankCount);
        assertEquals(1, repo.storedFeed(RecommendationRepository.RECENT).movieRanking.filterCount);
        assertEquals(1, repo.storedFeed(RecommendationRepository.TRENDING).movieRanking.rankCount);
        assertEquals(1, repo.storedFeed(RecommendationRepository.TRENDING).movieRanking.filterCount);
        assertSame(fRecent1.movies, fRecent2.movies);
        assertSame(fTrending1.movies, fTrending2.movies);
        assertEquals("tt103", fNuvio2.movies.get(0).id);

        // Legitimate invalidation 1: choose() invalidates rankedTaste, but keeps currentViewing cached.
        assertTrue(repo.choose(item("tt104", "movie", "Comedy", "Watchly", todayStr), RecommendationTaste.HIDE));
        assertNull(repo.cachedTaste());
        repo.feed(RecommendationRepository.NUVIO_CATALOGS, false);
        assertEquals(2, repo.tasteRebuildCount);
        assertEquals(1, repo.viewingMergeCount);

        // Legitimate invalidation 2: resetFeedback() invalidates rankedTaste, keeps currentViewing cached.
        assertTrue(repo.resetFeedback());
        assertNull(repo.cachedTaste());
        repo.feed(RecommendationRepository.NUVIO_CATALOGS, false);
        assertEquals(3, repo.tasteRebuildCount);
        assertEquals(1, repo.viewingMergeCount);

        // Legitimate invalidation 3: observe() invalidates both rankedTaste and cachedViewing.
        JSONObject observedPayload = new JSONObject()
                .put("movies", new JSONArray())
                .put("series", new JSONArray().put(seriesViewing("tt8001", "Crime", 2, 10, "", 2000L, false)));
        repo.observe(observedPayload);
        assertNull(repo.cachedTaste());
        repo.feed(RecommendationRepository.NUVIO_CATALOGS, false);
        assertEquals(4, repo.tasteRebuildCount);
        assertEquals(2, repo.viewingMergeCount);

        // Legitimate invalidation 4: account change in setNuvioAddons() invalidates rankedTaste.
        repo.setNuvioAddons(Collections.emptyList(), "account-2");
        assertNull(repo.cachedTaste());
    }

    @Test
    public void switchingShowSeriesRanksOnlyRequestedTabAndPreservesHasTmdb() throws Exception {
        String todayStr = LocalDate.now().minusDays(2).toString();
        RecommendationRepository repo = new RecommendationRepository(
                new JSONArray(), null, null, Collections.emptySet(), true, true, new RecommendationFeedback(new JSONArray()));

        List<CatalogItem> movies = Arrays.asList(
                item("tt101", "movie", "Drama", "Cinemeta", todayStr),
                item("tt102", "movie", "Crime", "Cinemeta", todayStr));
        // TMDb item is ONLY in shows, not movies.
        List<CatalogItem> shows = Arrays.asList(
                item("tt201", "series", "Drama", "TMDb", todayStr),
                item("tt202", "series", "Comedy", "Cinemeta", todayStr));

        repo.applyRefreshedFeed(RecommendationRepository.RECENT, movies, shows,
                RecommendationRepository.Feed.computeHasTmdb(movies, shows), 100L, 100L);

        // Observe tt101 as watched movie and tt202 as completed series.
        JSONObject observed = new JSONObject()
                .put("movies", new JSONArray().put(new JSONObject().put("id", "tt101").put("type", "movie")))
                .put("series", new JSONArray().put(seriesViewing("tt202", "Comedy", 1, 10, "watched", 1000L, false)));
        repo.observe(observed);

        // Request Movies tab only.
        RecommendationRepository.Feed moviesFeed1 = repo.feed(RecommendationRepository.RECENT, false);
        assertEquals(1, repo.storedFeed(RecommendationRepository.RECENT).movieRanking.rankCount);
        assertEquals(1, repo.storedFeed(RecommendationRepository.RECENT).movieRanking.filterCount);
        assertEquals(0, repo.storedFeed(RecommendationRepository.RECENT).showRanking.rankCount);
        assertEquals(0, repo.storedFeed(RecommendationRepository.RECENT).showRanking.filterCount);
        assertEquals(1, moviesFeed1.movies.size());
        assertEquals("tt102", moviesFeed1.movies.get(0).id);
        assertTrue(moviesFeed1.shows.isEmpty());
        // hasTmdb must remain true even when viewing Movies tab where only Shows has a TMDb item.
        assertTrue(RecommendationRepository.hasTmdb(moviesFeed1));

        // Repeated render on Movies tab reuses cached filtered list with zero re-ranking or re-filtering.
        RecommendationRepository.Feed moviesFeed2 = repo.feed(RecommendationRepository.RECENT, false);
        assertSame(moviesFeed1.movies, moviesFeed2.movies);
        assertEquals(1, repo.storedFeed(RecommendationRepository.RECENT).movieRanking.rankCount);
        assertEquals(1, repo.storedFeed(RecommendationRepository.RECENT).movieRanking.filterCount);

        // Switch to Shows tab: now shows are ranked once, movies untouched.
        RecommendationRepository.Feed showsFeed1 = repo.feed(RecommendationRepository.RECENT, true);
        assertEquals(1, repo.storedFeed(RecommendationRepository.RECENT).showRanking.rankCount);
        assertEquals(1, repo.storedFeed(RecommendationRepository.RECENT).showRanking.filterCount);
        assertEquals(1, repo.storedFeed(RecommendationRepository.RECENT).movieRanking.rankCount);
        assertEquals(1, showsFeed1.shows.size());
        assertEquals("tt201", showsFeed1.shows.get(0).id);
        assertTrue(showsFeed1.movies.isEmpty());
        assertTrue(RecommendationRepository.hasTmdb(showsFeed1));

        // Repeated render on Shows tab reuses cached filtered list.
        RecommendationRepository.Feed showsFeed2 = repo.feed(RecommendationRepository.RECENT, true);
        assertSame(showsFeed1.shows, showsFeed2.shows);
        assertEquals(1, repo.storedFeed(RecommendationRepository.RECENT).showRanking.filterCount);

        // Updating observations invalidates filtered cache on next render.
        repo.observe(new JSONObject().put("movie_ids", new JSONArray()).put("movies", new JSONArray()).put("series", new JSONArray()));
        RecommendationRepository.Feed moviesFeed3 = repo.feed(RecommendationRepository.RECENT, false);
        assertEquals(2, moviesFeed3.movies.size());
        assertEquals(2, repo.storedFeed(RecommendationRepository.RECENT).movieRanking.filterCount);
    }

    @Test
    public void optimizedMergeDiscoveryTasteAndFeedbackPreserveOutputAndDoNotMutateInputs() throws Exception {
        // 1. SeasonViewing.merge & mergeProgress immutability and equivalence
        JSONObject reviewed = seriesViewing("tt1", "Crime", 2, 3, "unfinished", 1000L, true);
        JSONObject live = seriesViewing("tt1", "Crime", 3, 10, "", 2000L, false);
        String reviewedBefore = reviewed.toString();
        String liveBefore = live.toString();

        JSONObject merged = SeasonViewing.merge(reviewed, live);
        JSONObject mergedProgress = SeasonViewing.mergeProgress(reviewed, live);

        assertEquals(reviewedBefore, reviewed.toString());
        assertEquals(liveBefore, live.toString());
        // Season 1 & 2 keep "unfinished" in merge(), but supersede to watched in mergeProgress().
        assertFalse(SeasonViewing.evaluate(merged).watched.contains(1));
        assertTrue(SeasonViewing.evaluate(merged).watched.contains(3));
        assertTrue(SeasonViewing.evaluate(mergedProgress).complete);
        assertEquals(3, merged.getJSONArray("seasons").length());

        // 2. DiscoveryTaste withMetadata fallback & immutability
        JSONObject sparseViewing = new JSONObject()
                .put("id", "tt10")
                .put("type", "series")
                .put("name", "Sparse Show")
                .put("seasons", new JSONArray().put(SeasonViewingTest.season(1, 8, 8, "watched")));
        JSONObject richCompleted = new JSONObject()
                .put("id", "tt10")
                .put("type", "series")
                .put("name", "Sparse Show")
                .put("completed", true)
                .put("genre", "Crime · Mystery")
                .put("cast", new JSONArray().put("Lead Actor"))
                .put("director", "Lead Director");
        JSONObject choice = new JSONObject()
                .put("id", "tt10")
                .put("type", "series")
                .put("name", "Sparse Show")
                .put("decision", RecommendationTaste.SEEN_LIKED)
                .put("seasons", new JSONArray().put(SeasonViewingTest.season(1, 8, 8, "watched")));

        JSONArray finishedArr = new JSONArray().put(richCompleted);
        JSONArray choicesArr = new JSONArray().put(choice);
        JSONArray viewingArr = new JSONArray().put(sparseViewing);
        JSONArray positivesArr = new JSONArray();

        String finishedBefore = finishedArr.toString();
        String choicesBefore = choicesArr.toString();
        String viewingBefore = viewingArr.toString();

        DiscoveryTaste taste = new DiscoveryTaste(finishedArr, choicesArr, viewingArr, positivesArr, Collections.emptySet());

        assertEquals(finishedBefore, finishedArr.toString());
        assertEquals(choicesBefore, choicesArr.toString());
        assertEquals(viewingBefore, viewingArr.toString());
        assertTrue(taste.learned());

        // Fallback metadata (genre, cast, director) must have been learned without mutating sparseViewing.
        CatalogItem genreMatch = new CatalogItem(new JSONObject().put("id", "tt20").put("type", "series").put("name", "G").put("genres", new JSONArray().put("Crime")));
        CatalogItem castMatch = new CatalogItem(new JSONObject().put("id", "tt21").put("type", "series").put("name", "C").put("cast", new JSONArray().put("Lead Actor")));
        CatalogItem dirMatch = new CatalogItem(new JSONObject().put("id", "tt22").put("type", "series").put("name", "D").put("directors", new JSONArray().put("Lead Director")));
        assertTrue(taste.score(genreMatch) > 0);
        assertTrue(taste.score(castMatch) > 0);
        assertTrue(taste.score(dirMatch) > 0);

        // 3. RecommendationFeedback shallow copy isolation
        JSONArray initialFeedback = new JSONArray().put(choice);
        String initialFeedbackBefore = initialFeedback.toString();
        RecommendationFeedback fb = new RecommendationFeedback(initialFeedback);
        JSONArray snapshot = fb.entries();
        assertEquals(1, snapshot.length());
        snapshot.put(new JSONObject().put("id", "tt999").put("type", "movie").put("decision", "hide"));
        snapshot.remove(0);
        assertEquals(1, fb.entries().length());
        assertEquals("tt10", fb.entries().getJSONObject(0).getString("id"));
        assertEquals(initialFeedbackBefore, initialFeedback.toString());
    }

    @Test
    public void microbenchmarkDataset1000Series300Feedback300ItemsPerFeed() throws Exception {
        String todayStr = LocalDate.now().minusDays(3).toString();
        JSONArray reviewed = new JSONArray();
        JSONArray observedSeries = new JSONArray();
        JSONArray completed = new JSONArray();
        JSONArray positives = new JSONArray();
        Set<String> watchedMovies = new HashSet<>();

        for (int i = 0; i < 1000; i++) {
            String id = "tt" + (100000 + i);
            String genre = GENRES[i % GENRES.length];
            reviewed.put(seriesViewing(id, genre, 5, i % 10, i % 7 == 0 ? "unfinished" : "", 1000L, true));
            observedSeries.put(seriesViewing(id, genre, 5, Math.min(10, (i % 10) + 2), "", 2000L, false));
            if (i < 200) {
                completed.put(itemJson("tt" + (200000 + i), "movie", genre, "", todayStr).put("completed", true));
                positives.put(itemJson("tt" + (200000 + i), "movie", genre, "", todayStr));
                watchedMovies.add("tt" + (200000 + i));
            }
        }

        JSONArray initialChoices = new JSONArray();
        for (int i = 0; i < 300; i++) {
            String id = "tt" + (300000 + i);
            String type = i % 2 == 0 ? "movie" : "series";
            String genre = GENRES[i % GENRES.length];
            String decision = i % 3 == 0 ? RecommendationTaste.MORE
                    : i % 3 == 1 ? RecommendationTaste.HIDE : RecommendationTaste.COMPLETED;
            JSONObject entry = itemJson(id, type, genre, "", todayStr).put("decision", decision);
            if ("series".equals(type) && RecommendationTaste.COMPLETED.equals(decision)) {
                JSONArray seasons = new JSONArray();
                for (int s = 1; s <= 3; s++) seasons.put(SeasonViewingTest.season(s, 10, 10, "watched"));
                entry.put("seasons", seasons);
            }
            initialChoices.put(entry);
        }

        RecommendationFeedback feedback = new RecommendationFeedback(initialChoices);
        RecommendationRepository repo = new RecommendationRepository(
                completed, reviewed, positives, watchedMovies, true, true, feedback);

        JSONObject observedPayload = new JSONObject()
                .put("movies", new JSONArray())
                .put("series", observedSeries)
                .put("movie_ids", new JSONArray());
        repo.observe(observedPayload);

        List<CatalogItem> moviesA = new ArrayList<>(300), showsA = new ArrayList<>(300);
        List<CatalogItem> moviesB = new ArrayList<>(300), showsB = new ArrayList<>(300);
        List<CatalogItem> moviesC = new ArrayList<>(300), showsC = new ArrayList<>(300);
        for (int i = 0; i < 300; i++) {
            String genre = GENRES[i % GENRES.length];
            moviesA.add(item("tt" + (400000 + i), "movie", genre, "Watchly", todayStr));
            showsA.add(item("tt" + (450000 + i), "series", genre, "Watchly", todayStr));
            moviesB.add(item("tt" + (500000 + i), "movie", genre, i == 0 ? "TMDb" : "Cinemeta", todayStr));
            showsB.add(item("tt" + (550000 + i), "series", genre, "Cinemeta", todayStr));
            moviesC.add(item("tt" + (600000 + i), "movie", genre, "Cinemeta", todayStr));
            showsC.add(item("tt" + (650000 + i), "series", genre, "Cinemeta", todayStr));
        }

        repo.applyRefreshedFeed(RecommendationRepository.NUVIO_CATALOGS, moviesA, showsA, false, 100L, 100L);
        repo.applyRefreshedFeed(RecommendationRepository.RECENT, moviesB, showsB, true, 100L, 100L);
        repo.applyRefreshedFeed(RecommendationRepository.TRENDING, moviesC, showsC, false, 100L, 100L);

        // Initial warm-up build
        repo.feed(RecommendationRepository.NUVIO_CATALOGS, false);
        repo.feed(RecommendationRepository.RECENT, false);
        repo.feed(RecommendationRepository.TRENDING, false);
        int baseTasteRebuilds = repo.tasteRebuildCount;
        int baseRecentRanks = repo.storedFeed(RecommendationRepository.RECENT).movieRanking.rankCount;
        int baseTrendingRanks = repo.storedFeed(RecommendationRepository.TRENDING).movieRanking.rankCount;

        // 1. Measure catalog refresh + feed() on active tab (10 iterations)
        int refreshIters = 10;
        long refreshStartNs = System.nanoTime();
        for (int i = 0; i < refreshIters; i++) {
            List<CatalogItem> refreshedMovies = new ArrayList<>(moviesA);
            repo.applyRefreshedFeed(RecommendationRepository.NUVIO_CATALOGS, refreshedMovies, showsA, false, 200L + i, 200L + i);
            repo.feed(RecommendationRepository.NUVIO_CATALOGS, false);
            repo.feed(RecommendationRepository.RECENT, false);
            repo.feed(RecommendationRepository.TRENDING, false);
        }
        double avgRefreshFeedMs = (System.nanoTime() - refreshStartNs) / 1_000_000.0 / refreshIters;

        assertEquals("Catalog refresh must trigger zero taste rebuilds", baseTasteRebuilds, repo.tasteRebuildCount);
        assertEquals("Catalog refresh must not re-rank untouched RECENT feed", baseRecentRanks, repo.storedFeed(RecommendationRepository.RECENT).movieRanking.rankCount);
        assertEquals("Catalog refresh must not re-rank untouched TRENDING feed", baseTrendingRanks, repo.storedFeed(RecommendationRepository.TRENDING).movieRanking.rankCount);
        assertEquals("Inactive shows tab must not be ranked", 0, repo.storedFeed(RecommendationRepository.NUVIO_CATALOGS).showRanking.rankCount);

        // 2. Measure legitimate taste() rebuild latency (with 1,000 series, 300 feedback entries)
        int tasteIters = 10;
        long tasteStartNs = System.nanoTime();
        for (int i = 0; i < tasteIters; i++) {
            repo.choose(moviesA.get(i), RecommendationTaste.MORE);
            repo.taste();
        }
        double avgTasteRebuildMs = (System.nanoTime() - tasteStartNs) / 1_000_000.0 / tasteIters;

        // 3. Measure full observe() + taste() rebuild latency (including SeasonViewing.mergeProgress on 1,000 series)
        int observeIters = 5;
        long observeStartNs = System.nanoTime();
        for (int i = 0; i < observeIters; i++) {
            repo.observe(observedPayload);
            repo.taste();
        }
        double avgObserveTasteMs = (System.nanoTime() - observeStartNs) / 1_000_000.0 / observeIters;

        System.out.printf("BENCHMARK (1000 series, 300 feedback, 300 items/feed): "
                        + "refresh+feed=%.2fms (0 taste rebuilds, 0 untouched feed re-ranks), "
                        + "feedback+taste=%.2fms, observe+taste=%.2fms%n",
                avgRefreshFeedMs, avgTasteRebuildMs, avgObserveTasteMs);
    }
}
