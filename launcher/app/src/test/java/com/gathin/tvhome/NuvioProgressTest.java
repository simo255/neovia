package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.time.Instant;
import java.util.Collections;
import java.util.HashMap;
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
}
