package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Opt-in Nuvio watched sync policy: only explicit watched/finished choices are pushed. */
final class FeedbackSyncPolicy {
    private FeedbackSyncPolicy() { }

    static void validate(String type, String id) throws Exception {
        if (!("movie".equals(type) || "series".equals(type)) || !id.matches("tt[0-9]+")) {
            throw new Exception("Unsupported title");
        }
    }

    static String action(String decision) {
        if (RecommendationTaste.SEEN.equals(decision)
                || RecommendationTaste.COMPLETED.equals(decision)
                || RecommendationTaste.SEEN_LIKED.equals(decision)) {
            return "watched";
        }
        return "";
    }

    static String[] actions(String decision) {
        String action = action(decision);
        return action.isEmpty() ? new String[0] : new String[]{action};
    }

    static void enqueue(JSONObject pending, JSONObject choice) throws Exception {
        String type = choice.getString("type");
        String id = choice.getString("id");
        validate(type, id);
        String key = type + ":" + id + ":watched";
        String[] actions = actions(choice.optString("decision"));
        if (actions.length == 0) {
            pending.remove(key);
            return;
        }
        if (!pending.has(key) && pending.length() >= 600) throw new Exception("Outbox full");
        pending.put(key, new JSONObject(choice.toString()).put("action", "watched"));
    }

    /** Produces Nuvio sync_push_watched_items rows for a movie or completed series. */
    static JSONArray nuvioWatchedItems(JSONObject choice, JSONArray videos, long nowMs) throws Exception {
        String id = choice.getString("id");
        String type = choice.getString("type");
        String title = choice.optString("name", "");
        validate(type, id);
        JSONArray rows = new JSONArray();
        if ("movie".equals(type)) {
            rows.put(new JSONObject()
                    .put("content_id", id)
                    .put("content_type", "movie")
                    .put("title", title)
                    .put("season", JSONObject.NULL)
                    .put("episode", JSONObject.NULL)
                    .put("watched_at", nowMs));
            return rows;
        }
        if (videos == null || videos.length() == 0 || videos.length() > 20_000) {
            throw new Exception("Episode metadata unavailable");
        }
        JSONArray seasons = choice.optJSONArray("seasons");
        Set<Integer> allowed = new HashSet<>();
        if (seasons != null) for (int i = 0; i < seasons.length(); i++) {
            JSONObject s = seasons.getJSONObject(i);
            if ("watched".equals(s.optString("status"))) allowed.add(s.getInt("season"));
        }
        List<JSONObject> sorted = new ArrayList<>();
        for (int i = 0; i < videos.length(); i++) sorted.add(videos.getJSONObject(i));
        sorted.sort(Comparator.comparingInt((JSONObject v) -> v.optInt("season", -1))
                .thenComparingInt(v -> v.optInt("episode", v.optInt("number", -1))));
        Instant now = Instant.ofEpochMilli(nowMs);
        Set<String> seen = new HashSet<>();
        for (JSONObject v : sorted) {
            int sn = v.optInt("season", -1);
            int en = v.optInt("episode", v.optInt("number", -1));
            if (sn <= 0 || en <= 0) continue;
            if (seasons != null && !allowed.contains(sn)) continue;
            try {
                if (!Instant.parse(v.optString("released")).isAfter(now) && seen.add(sn + ":" + en)) {
                    rows.put(new JSONObject()
                            .put("content_id", id)
                            .put("content_type", "series")
                            .put("title", v.optString("name", title))
                            .put("season", sn)
                            .put("episode", en)
                            .put("watched_at", nowMs));
                }
            } catch (java.time.format.DateTimeParseException ignored) { }
        }
        if (rows.length() == 0) throw new Exception("No dated aired episodes");
        return rows;
    }
}
