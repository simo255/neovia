package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.time.LocalDate;
import java.util.Collections;
import java.util.Map;
import static org.junit.Assert.*;

public class NuvioViewingTest {
    private static final LocalDate TODAY = LocalDate.of(2026, 12, 25);

    @Test public void extractsWatchedMovieIdsAndSeriesSeasonSummaries() throws Exception {
        JSONArray watched = new JSONArray()
                .put(new JSONObject().put("content_id", "tt100").put("content_type", "movie").put("watched_at", 1000))
                .put(new JSONObject().put("content_id", "tt200").put("content_type", "series").put("season", 1).put("episode", 1).put("watched_at", 2000))
                .put(new JSONObject().put("content_id", "tt200").put("content_type", "series").put("season", 1).put("episode", 2).put("watched_at", 3000));
        JSONArray videos = new JSONArray()
                .put(new JSONObject().put("season", 1).put("episode", 1).put("released", "2026-10-01T00:00:00Z"))
                .put(new JSONObject().put("season", 1).put("episode", 2).put("released", "2026-10-08T00:00:00Z"));
        Map<String, JSONObject> meta = Collections.singletonMap("series:tt200",
                new JSONObject().put("genres", new JSONArray().put("Drama")).put("videos", videos));

        JSONObject snapshot = NuvioViewing.update(new JSONObject(), watched, meta, TODAY);
        assertEquals(Collections.singleton("tt100"), NuvioViewing.movieIds(snapshot));
        assertEquals(1, snapshot.getJSONArray("series").length());
        JSONObject show = snapshot.getJSONArray("series").getJSONObject(0);
        assertTrue(SeasonViewing.evaluate(show).complete);
        assertTrue(NuvioViewing.sameEvidence(snapshot, new JSONObject(snapshot.toString())));
    }

    @Test public void unfinishedSeriesIsNotMarkedComplete() throws Exception {
        JSONArray watched = new JSONArray()
                .put(new JSONObject().put("content_id", "tt200").put("content_type", "series").put("season", 1).put("episode", 1));
        JSONArray videos = new JSONArray()
                .put(new JSONObject().put("season", 1).put("episode", 1).put("released", "2026-10-01T00:00:00Z"))
                .put(new JSONObject().put("season", 1).put("episode", 2).put("released", "2026-10-08T00:00:00Z"))
                .put(new JSONObject().put("season", 1).put("episode", 3).put("released", "2026-10-15T00:00:00Z"))
                .put(new JSONObject().put("season", 1).put("episode", 4).put("released", "2026-10-22T00:00:00Z"))
                .put(new JSONObject().put("season", 1).put("episode", 5).put("released", "2026-10-29T00:00:00Z"));
        Map<String, JSONObject> meta = Collections.singletonMap("series:tt200",
                new JSONObject().put("videos", videos));

        JSONObject snapshot = NuvioViewing.update(new JSONObject(), watched, meta, TODAY);
        assertFalse(SeasonViewing.evaluate(snapshot.getJSONArray("series").getJSONObject(0)).complete);
    }
}
