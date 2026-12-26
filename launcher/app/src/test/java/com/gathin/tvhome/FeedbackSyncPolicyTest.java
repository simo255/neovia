package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.time.Instant;
import static org.junit.Assert.*;

public class FeedbackSyncPolicyTest {
    private static final long NOW = Instant.parse("2026-10-25T18:00:00Z").toEpochMilli();

    private JSONObject choice(String type) throws Exception {
        return new JSONObject().put("id", "tt12345").put("type", type).put("name", "Example");
    }

    private JSONObject episode(int season, int number, String date) throws Exception {
        return new JSONObject().put("id", "tt12345:" + season + ":" + number)
                .put("season", season).put("episode", number).put("released", date);
    }

    @Test public void onlyWatchedChoicesQueueNuvioSync() throws Exception {
        JSONObject pending = new JSONObject();
        FeedbackSyncPolicy.enqueue(pending, choice("movie").put("decision", RecommendationTaste.MORE));
        FeedbackSyncPolicy.enqueue(pending, choice("movie").put("decision", RecommendationTaste.HIDE));
        assertEquals(0, pending.length());

        FeedbackSyncPolicy.enqueue(pending, choice("movie").put("decision", RecommendationTaste.SEEN_LIKED));
        assertEquals(1, pending.length());
        assertEquals("watched", pending.getJSONObject("movie:tt12345:watched").getString("action"));

        FeedbackSyncPolicy.enqueue(pending, choice("movie").put("decision", ""));
        assertEquals(0, pending.length());

        assertArrayEquals(new String[]{"watched"}, FeedbackSyncPolicy.actions(RecommendationTaste.SEEN_LIKED));
        assertArrayEquals(new String[]{"watched"}, FeedbackSyncPolicy.actions(RecommendationTaste.SEEN));
        assertArrayEquals(new String[]{"watched"}, FeedbackSyncPolicy.actions(RecommendationTaste.COMPLETED));
        assertArrayEquals(new String[0], FeedbackSyncPolicy.actions(RecommendationTaste.MORE));
        assertArrayEquals(new String[0], FeedbackSyncPolicy.actions(RecommendationTaste.HIDE));
    }

    @Test public void movieProducesSingleNuvioWatchedRowWithNullSeasonAndEpisode() throws Exception {
        JSONArray rows = FeedbackSyncPolicy.nuvioWatchedItems(choice("movie"), null, NOW);
        assertEquals(1, rows.length());
        JSONObject row = rows.getJSONObject(0);
        assertEquals("tt12345", row.getString("content_id"));
        assertEquals("movie", row.getString("content_type"));
        assertTrue(row.isNull("season"));
        assertTrue(row.isNull("episode"));
        assertEquals(NOW, row.getLong("watched_at"));
    }

    @Test public void seriesMarksOnlyAiredRegularEpisodes() throws Exception {
        JSONArray videos = new JSONArray()
                .put(episode(0, 1, "2020-01-01T00:00:00Z"))
                .put(episode(1, 1, "2026-10-24T00:00:00Z"))
                .put(episode(1, 2, "2027-01-01T00:00:00Z"))
                .put(episode(1, 3, ""))
                .put(episode(1, 4, "2026-10-25T20:00:00Z"));
        JSONArray rows = FeedbackSyncPolicy.nuvioWatchedItems(choice("series"), videos, NOW);
        assertEquals(1, rows.length());
        assertEquals(1, rows.getJSONObject(0).getInt("season"));
        assertEquals(1, rows.getJSONObject(0).getInt("episode"));
    }

    @Test public void unfinishedSeasonIsExcludedFromNuvioSync() throws Exception {
        JSONObject c = choice("series").put("seasons", new JSONArray()
                .put(new JSONObject().put("season", 1).put("status", "watched"))
                .put(new JSONObject().put("season", 2).put("status", "unfinished")));
        JSONArray videos = new JSONArray()
                .put(episode(1, 1, "2020-01-01T00:00:00Z"))
                .put(episode(2, 1, "2021-01-01T00:00:00Z"));
        JSONArray rows = FeedbackSyncPolicy.nuvioWatchedItems(c, videos, NOW);
        assertEquals(1, rows.length());
        assertEquals(1, rows.getJSONObject(0).getInt("season"));
    }

    @Test(expected = Exception.class) public void unknownEpisodeMetadataThrows() throws Exception {
        FeedbackSyncPolicy.nuvioWatchedItems(choice("series"), new JSONArray().put(episode(1, 1, "")), NOW);
    }
}
