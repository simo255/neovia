package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/** Summarizes Nuvio watched_items into RecommendationTaste / SeasonViewing evidence. */
final class NuvioViewing {
    static final int MAX_MOVIES = 5000, MAX_SERIES = 1000;

    private NuvioViewing() { }

    static Set<String> movieIds(JSONObject snapshot) {
        return new HashSet<>(records(snapshot == null ? null : snapshot.optJSONArray("movies"), "movie", MAX_MOVIES).keySet());
    }

    static JSONObject update(JSONObject previous, JSONArray watchedRows,
            Map<String, JSONObject> metaByKey, LocalDate today) throws Exception {
        return update(previous, NuvioProgress.index(null, watchedRows, 0L), metaByKey, today, true);
    }

    static JSONObject update(JSONObject previous, NuvioProgress.SyncIndex index,
            Map<String, JSONObject> metaByKey, LocalDate today) throws Exception {
        return update(previous, index, metaByKey, today, true);
    }

    static JSONObject updateSeries(JSONObject previous, NuvioProgress.SyncIndex index,
            Map<String, JSONObject> metaByKey, LocalDate today) throws Exception {
        return update(previous, index, metaByKey, today, false);
    }

    private static JSONObject update(JSONObject previous, NuvioProgress.SyncIndex index,
            Map<String, JSONObject> metaByKey, LocalDate today, boolean applyMovies) throws Exception {
        Map<String, JSONObject> movies = records(previous == null ? null : previous.optJSONArray("movies"), "movie", MAX_MOVIES);
        Map<String, JSONObject> shows = records(previous == null ? null : previous.optJSONArray("series"), "series", MAX_SERIES);

        if (index != null) {
            if (applyMovies) {
                for (String id : index.watchedMovieImdbIds) {
                    JSONObject record = new JSONObject().put("id", id).put("type", "movie");
                    movies.remove(id);
                    movies.put(id, record);
                }
            }

            if (metaByKey != null && !metaByKey.isEmpty()) {
                for (Map.Entry<String, Set<String>> entry : index.viewingSeriesEpisodes.entrySet()) {
                    String id = entry.getKey();
                    JSONObject meta = metaByKey.get("series:" + id);
                    if (meta == null) continue;
                    JSONArray videos = meta.optJSONArray("videos");
                    if (videos == null) continue;
                    JSONObject summary = buildSeriesSummary(id, entry.getValue(), videos, meta,
                            index.viewingSeriesUpdated.getOrDefault(id, 0L), today);
                    if (summary == null) continue;
                    shows.remove(id);
                    shows.put(id, summary);
                }
            }
        }

        trim(movies, MAX_MOVIES);
        trim(shows, MAX_SERIES);
        return new JSONObject()
                .put("schema", 1)
                .put("movies", new JSONArray(movies.values()))
                .put("series", new JSONArray(shows.values()));
    }

    static boolean sameEvidence(JSONObject a, JSONObject b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return movieIds(a).equals(movieIds(b))
                && seriesSignature(a).equals(seriesSignature(b));
    }

    private static JSONObject buildSeriesSummary(String id, Set<String> watchedEpKeys,
            JSONArray videos, JSONObject meta, long updatedAt, LocalDate today) {
        try {
            TreeMap<Integer, JSONObject> seasons = new TreeMap<>();
            for (int i = 0; i < Math.min(10_000, videos.length()); i++) {
                JSONObject v = videos.optJSONObject(i);
                if (v == null) continue;
                int sn = v.optInt("season", -1);
                int en = v.optInt("episode", v.optInt("number", -1));
                if (sn <= 0 || en <= 0) continue;
                JSONObject season = seasons.get(sn);
                if (season == null) {
                    season = new JSONObject()
                            .put("season", sn).put("total", 0).put("watched", 0)
                            .put("aired", 0).put("future", 0).put("undated", 0);
                    seasons.put(sn, season);
                }
                season.put("total", season.getInt("total") + 1);
                String bucket = "undated";
                String rel = v.optString("released", "");
                if (rel.length() >= 10) {
                    try {
                        bucket = LocalDate.parse(rel.substring(0, 10)).isAfter(today) ? "future" : "aired";
                    } catch (Exception ignored) { }
                }
                season.put(bucket, season.getInt(bucket) + 1);
                if (!"future".equals(bucket) && watchedEpKeys.contains(sn + ":" + en)) {
                    season.put("watched", season.getInt("watched") + 1);
                }
            }
            if (seasons.isEmpty()) return null;
            return new JSONObject()
                    .put("id", id)
                    .put("type", "series")
                    .put("seasons", new JSONArray(seasons.values()))
                    .put("updated_at", updatedAt)
                    .put("genres", new JSONArray(CatalogItem.strings(meta.optJSONArray("genres"), 12)));
        } catch (Exception ignored) {
            return null;
        }
    }

    private static String seriesSignature(JSONObject snapshot) {
        Map<String, JSONObject> shows = records(snapshot.optJSONArray("series"), "series", MAX_SERIES);
        TreeMap<String, String> sig = new TreeMap<>();
        for (Map.Entry<String, JSONObject> e : shows.entrySet()) {
            sig.put(e.getKey(), e.getValue().optJSONArray("seasons") == null ? "" : e.getValue().optJSONArray("seasons").toString());
        }
        return sig.toString();
    }

    private static Map<String, JSONObject> records(JSONArray values, String type, int limit) {
        Map<String, JSONObject> result = new LinkedHashMap<>();
        if (values != null) {
            for (int i = 0; i < Math.min(limit, values.length()); i++) {
                JSONObject item = values.optJSONObject(i);
                if (item != null && type.equals(item.optString("type"))
                        && NuvioProgress.isImdbId(item.optString("id"))) {
                    result.put(item.optString("id"), item);
                }
            }
        }
        return result;
    }

    private static void trim(Map<String, JSONObject> map, int max) {
        while (map.size() > max) map.remove(map.keySet().iterator().next());
    }
}
