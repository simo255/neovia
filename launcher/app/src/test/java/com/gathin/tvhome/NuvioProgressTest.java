package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import static org.junit.Assert.*;

public class NuvioProgressTest {
    private static final long NOW = Instant.parse("2026-12-25T18:00:00Z").toEpochMilli();

    @Test public void buildsInProgressItemsAndExcludesFinishedOnes() throws Exception {
        JSONArray progress = new JSONArray()
                .put(new JSONObject().put("content_id", "tt100").put("content_type", "movie")
                        .put("video_id", "tt100").put("position", 1800_000L).put("duration", 7200_000L)
                        .put("last_watched", NOW - 1000))
                .put(new JSONObject().put("content_id", "tt200").put("content_type", "movie")
                        .put("video_id", "tt200").put("position", 3000_000L).put("duration", 3600_000L)
                        .put("last_watched", NOW - 500));
        JSONArray watched = new JSONArray()
                .put(new JSONObject().put("content_id", "tt200").put("content_type", "movie")
                        .put("watched_at", NOW - 100));
        Map<String, JSONObject> lib = new HashMap<>();
        lib.put("movie:tt100", new JSONObject().put("content_id", "tt100").put("content_type", "movie")
                .put("name", "Example Movie").put("poster", "https://images.metahub.space/poster/small/tt100/img"));

        List<NuvioProgress.Item> items = NuvioProgress.build(progress, watched, lib, Collections.emptyMap(), false, NOW);
        assertEquals(1, items.size());
        NuvioProgress.Item item = items.get(0);
        assertEquals("tt100", item.id);
        assertEquals("Example Movie", item.name);
        assertEquals(25, item.percent());
        assertEquals(90, item.minutesLeft());
    }

    @Test public void findsNextAiredAndUpcomingSeriesEpisodes() throws Exception {
        JSONArray progress = new JSONArray()
                .put(new JSONObject().put("content_id", "tt300").put("content_type", "series")
                        .put("video_id", "tt300:1:1").put("season", 1).put("episode", 1)
                        .put("position", 2700_000L).put("duration", 2700_000L).put("last_watched", NOW - 10_000));
        JSONArray videos = new JSONArray()
                .put(new JSONObject().put("id", "tt300:1:1").put("season", 1).put("episode", 1).put("released", "2026-12-01T00:00:00Z"))
                .put(new JSONObject().put("id", "tt300:1:2").put("season", 1).put("episode", 2).put("released", "2026-12-10T00:00:00Z"))
                .put(new JSONObject().put("id", "tt300:1:3").put("season", 1).put("episode", 3).put("released", "2027-01-05T00:00:00Z"));
        Map<String, JSONObject> meta = Collections.singletonMap("series:tt300",
                new JSONObject().put("name", "Example Show").put("poster", "").put("videos", videos));

        List<NuvioProgress.Item> resume = NuvioProgress.build(progress, new JSONArray(), Collections.emptyMap(), meta, false, NOW);
        assertEquals(1, resume.size());
        assertEquals(NuvioProgress.NEXT, resume.get(0).kind);
        assertEquals("S1 · E2", resume.get(0).episodeLabel());

        List<NuvioProgress.Item> upcoming = NuvioProgress.build(progress, new JSONArray(), Collections.emptyMap(), meta, true, NOW);
        assertEquals(1, upcoming.size());
        assertEquals(NuvioProgress.UPCOMING, upcoming.get(0).kind);
        assertEquals("S1 · E3", upcoming.get(0).episodeLabel());
    }

    @Test public void parsesLibraryItemsSortedByAddedAt() throws Exception {
        JSONArray rows = new JSONArray()
                .put(new JSONObject().put("content_id", "tt1").put("content_type", "movie").put("name", "Older").put("added_at", 10))
                .put(new JSONObject().put("content_id", "tt2").put("content_type", "movie").put("name", "Newer").put("added_at", 20))
                .put(new JSONObject().put("content_id", "tt3").put("content_type", "series").put("name", "Show").put("added_at", 30));
        List<CatalogItem> movies = NuvioProgress.libraryItems(rows, "movie");
        assertEquals(2, movies.size());
        assertEquals("tt2", movies.get(0).id);
        assertEquals("tt1", movies.get(1).id);
        assertEquals(1, NuvioProgress.libraryItems(rows, "series").size());
    }

    @Test public void tieBreaksDuplicateSeasonEpisodeEntriesByFirstOccurrence() throws Exception {
        JSONArray progress = new JSONArray()
                .put(new JSONObject().put("content_id", "tt301").put("content_type", "series")
                        .put("video_id", "tt301:1:1").put("season", 1).put("episode", 1)
                        .put("position", 2700_000L).put("duration", 2700_000L).put("last_watched", NOW - 10_000));
        // Unsorted videos with duplicate (1, 2) and duplicate future (1, 3)
        JSONArray videos = new JSONArray()
                .put(new JSONObject().put("id", "tt301:1:3:first").put("season", 1).put("episode", 3).put("released", "2027-01-10T00:00:00Z"))
                .put(new JSONObject().put("id", "tt301:1:2:first").put("season", 1).put("episode", 2).put("released", "2026-12-10T00:00:00Z"))
                .put(new JSONObject().put("id", "tt301:1:2:second").put("season", 1).put("episode", 2).put("released", "2026-12-11T00:00:00Z"))
                .put(new JSONObject().put("id", "tt301:1:3:second").put("season", 1).put("episode", 3).put("released", "2027-01-10T00:00:00Z"));
        Map<String, JSONObject> meta = Collections.singletonMap("series:tt301",
                new JSONObject().put("name", "Dup Show").put("poster", "").put("videos", videos));

        List<NuvioProgress.Item> resume = NuvioProgress.build(progress, new JSONArray(), Collections.emptyMap(), meta, false, NOW);
        assertEquals(1, resume.size());
        assertEquals("tt301:1:2:first", resume.get(0).video);

        List<NuvioProgress.Item> upcoming = NuvioProgress.build(progress, new JSONArray(), Collections.emptyMap(), meta, true, NOW);
        assertEquals(1, upcoming.size());
        assertEquals("tt301:1:3:first", upcoming.get(0).video);
    }

    @Test public void tieBreaksEqualFutureReleaseTimestampsBySmallestSeasonEpisode() throws Exception {
        JSONArray progress = new JSONArray()
                .put(new JSONObject().put("content_id", "tt302").put("content_type", "series")
                        .put("video_id", "tt302:1:1").put("season", 1).put("episode", 1)
                        .put("position", 2700_000L).put("duration", 2700_000L).put("last_watched", NOW - 10_000));
        // Multiple episodes dropping on the exact same timestamp in reverse order
        JSONArray videos = new JSONArray()
                .put(new JSONObject().put("id", "tt302:2:1").put("season", 2).put("episode", 1).put("released", "2027-02-01T08:00:00Z"))
                .put(new JSONObject().put("id", "tt302:1:4").put("season", 1).put("episode", 4).put("released", "2027-02-01T08:00:00Z"))
                .put(new JSONObject().put("id", "tt302:1:3").put("season", 1).put("episode", 3).put("released", "2027-02-01T08:00:00Z"))
                .put(new JSONObject().put("id", "tt302:1:5").put("season", 1).put("episode", 5).put("released", "2027-02-08T08:00:00Z"));
        Map<String, JSONObject> meta = Collections.singletonMap("series:tt302",
                new JSONObject().put("name", "Drop Show").put("poster", "").put("videos", videos));

        List<NuvioProgress.Item> upcoming = NuvioProgress.build(progress, new JSONArray(), Collections.emptyMap(), meta, true, NOW);
        assertEquals(1, upcoming.size());
        assertEquals("tt302:1:3", upcoming.get(0).video);
        assertEquals("S1 · E3", upcoming.get(0).episodeLabel());
    }

    @Test public void unairedNextEpisodeDoesNotSkipToLaterEpisode() throws Exception {
        JSONArray progress = new JSONArray()
                .put(new JSONObject().put("content_id", "tt303").put("content_type", "series")
                        .put("video_id", "tt303:1:1").put("season", 1).put("episode", 1)
                        .put("position", 2700_000L).put("duration", 2700_000L).put("last_watched", NOW - 10_000));
        // S1E2 is unaired; S1E3 has an empty released string (would otherwise look aired if skipped)
        JSONArray videos = new JSONArray()
                .put(new JSONObject().put("id", "tt303:1:3").put("season", 1).put("episode", 3).put("released", ""))
                .put(new JSONObject().put("id", "tt303:1:2").put("season", 1).put("episode", 2).put("released", "2027-01-15T00:00:00Z"))
                .put(new JSONObject().put("id", "tt303:1:1").put("season", 1).put("episode", 1).put("released", "2026-12-01T00:00:00Z"));
        Map<String, JSONObject> meta = Collections.singletonMap("series:tt303",
                new JSONObject().put("name", "Unaired Show").put("poster", "").put("videos", videos));

        List<NuvioProgress.Item> resume = NuvioProgress.build(progress, new JSONArray(), Collections.emptyMap(), meta, false, NOW);
        assertTrue(resume.isEmpty());
    }

    @Test public void handlesNonImdbIdsInProgressAndWatchedWithoutImdbLookups() throws Exception {
        JSONArray progress = new JSONArray()
                .put(new JSONObject().put("content_id", "kitsu:42").put("content_type", "series")
                        .put("video_id", "kitsu:42:1:1").put("season", 1).put("episode", 1)
                        .put("position", 1400_000L).put("duration", 1400_000L).put("last_watched", NOW - 5_000))
                .put(new JSONObject().put("content_id", "tmdb:999").put("content_type", "movie")
                        .put("video_id", "tmdb:999").put("position", 600_000L).put("duration", 3600_000L)
                        .put("last_watched", NOW - 2_000));
        JSONArray watched = new JSONArray()
                .put(new JSONObject().put("content_id", "tmdb:999").put("content_type", "movie").put("watched_at", NOW - 1_000));
        JSONArray videos = new JSONArray()
                .put(new JSONObject().put("id", "kitsu:42:1:2").put("season", 1).put("episode", 2).put("released", "2026-12-20T00:00:00Z"))
                .put(new JSONObject().put("id", "kitsu:42:1:3").put("season", 1).put("episode", 3).put("released", "2027-01-02T00:00:00Z"));
        Map<String, JSONObject> meta = Collections.singletonMap("series:kitsu:42",
                new JSONObject().put("name", "Anime Show").put("poster", "").put("videos", videos));

        // Non-IMDb IDs are excluded from IMDb-only metadata lookups
        assertTrue(NuvioProgress.lookups(progress, watched, Collections.emptyMap(), NOW).isEmpty());

        // tmdb:999 is excluded as watched; kitsu:42 advances to S1E2 and surfaces S1E3 upcoming
        List<NuvioProgress.Item> resume = NuvioProgress.build(progress, watched, Collections.emptyMap(), meta, false, NOW);
        assertEquals(1, resume.size());
        assertEquals("kitsu:42", resume.get(0).id);
        assertEquals("S1 · E2", resume.get(0).episodeLabel());

        List<NuvioProgress.Item> upcoming = NuvioProgress.build(progress, watched, Collections.emptyMap(), meta, true, NOW);
        assertEquals(1, upcoming.size());
        assertEquals("kitsu:42", upcoming.get(0).id);
        assertEquals("S1 · E3", upcoming.get(0).episodeLabel());
    }

    @Test public void sharedSyncIndexMatchesLegacySingleCallOutputs() throws Exception {
        JSONArray progress = new JSONArray()
                .put(new JSONObject().put("content_id", "tt100").put("content_type", "movie")
                        .put("video_id", "tt100").put("position", 900_000L).put("duration", 5400_000L)
                        .put("last_watched", NOW - 30_000))
                .put(new JSONObject().put("content_id", "tt100").put("content_type", "movie")
                        .put("video_id", "tt100").put("position", 1800_000L).put("duration", 5400_000L)
                        .put("last_watched", NOW - 10_000))
                .put(new JSONObject().put("content_id", "tt200").put("content_type", "movie")
                        .put("video_id", "tt200").put("position", 1200_000L).put("duration", 3600_000L)
                        .put("last_watched", NOW - 5_000))
                .put(new JSONObject().put("content_id", "tt300").put("content_type", "series")
                        .put("video_id", "tt300:1:1").put("season", 1).put("episode", 1)
                        .put("position", 2700_000L).put("duration", 2700_000L)
                        .put("last_watched", NOW - 20_000));
        JSONArray watched = new JSONArray()
                .put(new JSONObject().put("content_id", "tt200").put("content_type", "movie").put("watched_at", NOW - 1_000))
                .put(new JSONObject().put("content_id", "tt400").put("content_type", "series")
                        .put("season", 1).put("episode", 1).put("watched_at", NOW - 10 * 86_400_000L))
                .put(new JSONObject().put("content_id", "tt401").put("content_type", "series")
                        .put("season", 1).put("episode", 1).put("watched_at", NOW - 10 * 86_400_000L))
                .put(new JSONObject().put("content_id", "tt400").put("content_type", "series")
                        .put("season", 1).put("episode", 2).put("watched_at", NOW - 2 * 86_400_000L))
                .put(new JSONObject().put("content_id", "kitsu:77").put("content_type", "movie").put("watched_at", NOW - 500));

        Map<String, JSONObject> lib = new LinkedHashMap<>();
        lib.put("movie:tt100", new JSONObject().put("content_id", "tt100").put("content_type", "movie")
                .put("name", "Movie 100").put("poster", "https://example.test/tt100.jpg"));
        lib.put("series:tt500", new JSONObject().put("content_id", "tt500").put("content_type", "series")
                .put("name", "Followed 500").put("poster", "https://example.test/tt500.jpg"));

        Map<String, JSONObject> meta = new LinkedHashMap<>();
        meta.put("series:tt300", new JSONObject().put("name", "Show 300").put("poster", "p300")
                .put("genres", new JSONArray().put("Sci-Fi"))
                .put("videos", new JSONArray()
                        .put(new JSONObject().put("id", "tt300:1:2").put("season", 1).put("episode", 2).put("released", "2026-12-15T00:00:00Z"))
                        .put(new JSONObject().put("id", "tt300:1:3").put("season", 1).put("episode", 3).put("released", "2027-01-10T00:00:00Z"))));
        meta.put("series:tt400", new JSONObject().put("name", "Show 400").put("poster", "p400")
                .put("genres", new JSONArray().put("Drama"))
                .put("videos", new JSONArray()
                        .put(new JSONObject().put("id", "tt400:1:1").put("season", 1).put("episode", 1).put("released", "2026-12-01T00:00:00Z"))
                        .put(new JSONObject().put("id", "tt400:1:2").put("season", 1).put("episode", 2).put("released", "2026-12-08T00:00:00Z"))
                        .put(new JSONObject().put("id", "tt400:1:3").put("season", 1).put("episode", 3).put("released", "2026-12-24T00:00:00Z"))));

        LocalDate today = LocalDate.of(2026, 12, 25);
        NuvioProgress.SyncIndex syncIndex = NuvioProgress.index(progress, watched, NOW);

        // Lookups equivalence
        List<NuvioProgress.Lookup> legacyLookups = NuvioProgress.lookups(progress, watched, lib, NOW);
        List<NuvioProgress.Lookup> indexedLookups = NuvioProgress.lookups(syncIndex, lib);
        assertEquals(legacyLookups.size(), indexedLookups.size());
        for (int i = 0; i < legacyLookups.size(); i++) {
            assertEquals(legacyLookups.get(i).key(), indexedLookups.get(i).key());
        }

        // Continue Watching equivalence
        List<NuvioProgress.Item> legacyWatching = NuvioProgress.build(progress, watched, lib, meta, false, NOW);
        List<NuvioProgress.Item> indexedWatching = NuvioProgress.build(syncIndex, lib, meta, false, NOW);
        assertEquals(NuvioProgress.json(legacyWatching).toString(), NuvioProgress.json(indexedWatching).toString());

        // Coming Next equivalence
        List<NuvioProgress.Item> legacyUpcoming = NuvioProgress.build(progress, watched, lib, meta, true, NOW);
        List<NuvioProgress.Item> indexedUpcoming = NuvioProgress.build(syncIndex, lib, meta, true, NOW);
        assertEquals(NuvioProgress.json(legacyUpcoming).toString(), NuvioProgress.json(indexedUpcoming).toString());

        // Viewing two-stage equivalence
        JSONObject legacyMovieViewing = NuvioViewing.update(new JSONObject(), watched, Collections.emptyMap(), today);
        JSONObject legacyFullViewing = NuvioViewing.update(legacyMovieViewing, watched, meta, today);
        JSONObject indexedMovieViewing = NuvioViewing.update(new JSONObject(), syncIndex, Collections.emptyMap(), today);
        JSONObject indexedFullViewing = NuvioViewing.updateSeries(indexedMovieViewing, syncIndex, meta, today);
        assertEquals(legacyMovieViewing.toString(), indexedMovieViewing.toString());
        assertEquals(legacyFullViewing.toString(), indexedFullViewing.toString());
    }

    @Test public void syncIndexScansProgressAndWatchedRowsExactlyOnceAcrossAllStages() throws Exception {
        final int[] progressReads = {0};
        final int[] watchedReads = {0};
        JSONArray progress = new JSONArray() {
            @Override public JSONObject optJSONObject(int index) {
                progressReads[0]++;
                return super.optJSONObject(index);
            }
        };
        progress.put(new JSONObject().put("content_id", "tt100").put("content_type", "movie")
                .put("video_id", "tt100").put("position", 1000L).put("duration", 5000L).put("last_watched", NOW - 1000));
        progress.put(new JSONObject().put("content_id", "tt300").put("content_type", "series")
                .put("video_id", "tt300:1:1").put("season", 1).put("episode", 1)
                .put("position", 2700L).put("duration", 2700L).put("last_watched", NOW - 2000));

        JSONArray watched = new JSONArray() {
            @Override public JSONObject optJSONObject(int index) {
                watchedReads[0]++;
                return super.optJSONObject(index);
            }
        };
        watched.put(new JSONObject().put("content_id", "tt200").put("content_type", "movie").put("watched_at", NOW - 500));
        watched.put(new JSONObject().put("content_id", "tt300").put("content_type", "series")
                .put("season", 1).put("episode", 1).put("watched_at", NOW - 1500));

        Map<String, JSONObject> lib = Collections.emptyMap();
        Map<String, JSONObject> meta = Collections.singletonMap("series:tt300", new JSONObject()
                .put("name", "Show 300").put("poster", "")
                .put("videos", new JSONArray()
                        .put(new JSONObject().put("id", "tt300:1:2").put("season", 1).put("episode", 2).put("released", "2026-12-15T00:00:00Z"))
                        .put(new JSONObject().put("id", "tt300:1:3").put("season", 1).put("episode", 3).put("released", "2027-01-10T00:00:00Z"))));

        LocalDate today = LocalDate.of(2026, 12, 25);
        NuvioProgress.SyncIndex syncIndex = NuvioProgress.index(progress, watched, NOW);
        JSONObject movieViewing = NuvioViewing.update(new JSONObject(), syncIndex, Collections.emptyMap(), today);
        List<NuvioProgress.Lookup> lookups = NuvioProgress.lookups(syncIndex, lib);
        List<NuvioProgress.Item> watching = NuvioProgress.build(syncIndex, lib, meta, false, NOW);
        List<NuvioProgress.Item> upcoming = NuvioProgress.build(syncIndex, lib, meta, true, NOW);
        JSONObject fullViewing = NuvioViewing.updateSeries(movieViewing, syncIndex, meta, today);

        assertEquals(progress.length(), progressReads[0]);
        assertEquals(watched.length(), watchedReads[0]);
        assertFalse(lookups.isEmpty());
        assertEquals(2, watching.size());
        assertEquals(1, upcoming.size());
        assertEquals(1, fullViewing.getJSONArray("series").length());
    }
}
