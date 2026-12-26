package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Nuvio Continue Watching, Next Episode, and Coming Next builder. */
final class NuvioProgress {
    static final int PROGRESS = 0, NEXT = 1, NEW = 2, UPCOMING = 3;
    static final int MAX_LOOKUPS = 8, MAX_ITEMS = 30;
    private static final long DAY = 86_400_000L;
    private static final int MAX_EPISODES = 10_000;
    private static final Pattern IDENTITY_PATTERN = Pattern.compile("[A-Za-z0-9][A-Za-z0-9:._-]{0,199}");
    private static final Pattern IMDB_ID_PATTERN = Pattern.compile("tt[0-9]+");
    private static final Pattern DIGITS_PATTERN = Pattern.compile("[0-9]+");

    static final class Item {
        final String id, type, name, poster, video;
        final int season, episode, kind;
        final long position, duration, engaged, release;

        Item(JSONObject o) {
            id = o.optString("id");
            type = o.optString("type");
            name = o.optString("name");
            poster = o.optString("poster");
            video = o.optString("video");
            season = Math.max(0, o.optInt("season", 0));
            episode = Math.max(0, o.optInt("episode", 0));
            position = Math.max(0, o.optLong("position"));
            duration = Math.max(0, o.optLong("duration"));
            engaged = o.optLong("engaged");
            release = o.optLong("release");
            kind = o.optInt("kind");
        }

        boolean valid() {
            return identity(id) && ("movie".equals(type) || "series".equals(type))
                    && !name.trim().isEmpty() && (video.isEmpty() || identity(video))
                    && kind >= 0 && kind <= UPCOMING;
        }

        String key() { return type + ":" + id; }

        int percent() {
            return duration == 0 || position <= 1 ? -1 : (int) Math.min(100, 100.0 * position / duration);
        }

        long minutesLeft() {
            return duration <= position || position <= 1 ? 0 : (duration - position + 59_999) / 60_000;
        }

        String episodeLabel() {
            if (season > 0 && episode > 0) return "S" + season + " · E" + episode;
            String[] parts = video.split(":");
            if (parts.length >= 3 && DIGITS_PATTERN.matcher(parts[parts.length - 2]).matches()
                    && DIGITS_PATTERN.matcher(parts[parts.length - 1]).matches()) {
                return "S" + parts[parts.length - 2] + " · E" + parts[parts.length - 1];
            }
            return "";
        }

        JSONObject json() throws Exception {
            return new JSONObject()
                    .put("id", id)
                    .put("type", type)
                    .put("name", name)
                    .put("poster", poster)
                    .put("video", video)
                    .put("season", season)
                    .put("episode", episode)
                    .put("position", position)
                    .put("duration", duration)
                    .put("engaged", engaged)
                    .put("release", release)
                    .put("kind", kind);
        }

        Item withEpisode(JSONObject ep, int nextKind) throws Exception {
            return new Item(json()
                    .put("video", ep.optString("id"))
                    .put("season", ep.optInt("season", 0))
                    .put("episode", ep.optInt("episode", ep.optInt("number", 0)))
                    .put("position", 0)
                    .put("duration", 0)
                    .put("release", time(ep.optString("released")))
                    .put("kind", nextKind));
        }
    }

    static final class Lookup {
        final String type, id;
        Lookup(String type, String id) { this.type = type; this.id = id; }
        String key() { return type + ":" + id; }
    }

    /** Immutable single-pass index of progressRows and watchedRows shared across sync stages. */
    static final class SyncIndex {
        final List<JSONObject> latestProgress;
        final Set<String> watchedExact;
        final Map<String, Long> latestWatchedSeries;
        final Map<String, int[]> latestWatchedEp;
        final List<String> recentWatchedSeriesIds;
        final List<String> watchedMovieImdbIds;
        final Map<String, Set<String>> viewingSeriesEpisodes;
        final Map<String, Long> viewingSeriesUpdated;

        SyncIndex(List<JSONObject> latestProgress,
                Set<String> watchedExact,
                Map<String, Long> latestWatchedSeries,
                Map<String, int[]> latestWatchedEp,
                List<String> recentWatchedSeriesIds,
                List<String> watchedMovieImdbIds,
                Map<String, Set<String>> viewingSeriesEpisodes,
                Map<String, Long> viewingSeriesUpdated) {
            this.latestProgress = latestProgress;
            this.watchedExact = watchedExact;
            this.latestWatchedSeries = latestWatchedSeries;
            this.latestWatchedEp = latestWatchedEp;
            this.recentWatchedSeriesIds = recentWatchedSeriesIds;
            this.watchedMovieImdbIds = watchedMovieImdbIds;
            this.viewingSeriesEpisodes = viewingSeriesEpisodes;
            this.viewingSeriesUpdated = viewingSeriesUpdated;
        }
    }

    private NuvioProgress() { }

    static boolean identity(String id) {
        return id != null && IDENTITY_PATTERN.matcher(id).matches();
    }

    static boolean isImdbId(String id) {
        return id != null && IMDB_ID_PATTERN.matcher(id).matches();
    }

    static SyncIndex index(JSONArray progressRows, JSONArray watchedRows, long now) {
        List<JSONObject> latestProgress = latestPerTitle(progressRows);
        Set<String> watchedExact = new HashSet<>();
        Map<String, Long> latestWatchedSeries = new HashMap<>();
        Map<String, int[]> latestWatchedEp = new HashMap<>();
        Map<String, long[]> recentSeriesBest = new HashMap<>();
        LinkedHashSet<String> watchedMovieImdbIds = new LinkedHashSet<>();
        Map<String, Set<String>> viewingSeriesEpisodes = new HashMap<>();
        Map<String, Long> viewingSeriesUpdated = new HashMap<>();

        if (watchedRows != null) {
            for (int i = 0; i < watchedRows.length(); i++) {
                JSONObject row = watchedRows.optJSONObject(i);
                if (row == null) continue;
                String id = row.optString("content_id");
                String type = normalizeType(row.optString("content_type"));
                if (type.isEmpty()) continue;

                boolean validIdentity = identity(id);
                boolean imdb = isImdbId(id);
                if (!validIdentity && !imdb) continue;

                if ("movie".equals(type)) {
                    if (validIdentity) {
                        watchedExact.add("movie:" + id);
                    }
                    if (imdb) {
                        watchedMovieImdbIds.remove(id);
                        watchedMovieImdbIds.add(id);
                    }
                } else if ("series".equals(type)) {
                    int s = row.isNull("season") ? 0 : row.optInt("season", 0);
                    int e = row.isNull("episode") ? 0 : row.optInt("episode", 0);
                    long at = row.optLong("watched_at");

                    if (validIdentity && s > 0 && e > 0) {
                        watchedExact.add("series:" + id + ":" + s + ":" + e);
                        long prevAt = latestWatchedSeries.getOrDefault(id, -1L);
                        int[] prevEp = latestWatchedEp.get(id);
                        if (at > prevAt || (at == prevAt && (prevEp == null || s > prevEp[0] || (s == prevEp[0] && e > prevEp[1])))) {
                            latestWatchedSeries.put(id, at);
                            latestWatchedEp.put(id, new int[]{s, e});
                        }
                    }
                    if (imdb) {
                        if (at <= 0 || now - at <= 120 * DAY) {
                            long[] prev = recentSeriesBest.get(id);
                            if (prev == null || at > prev[0]) {
                                recentSeriesBest.put(id, new long[]{at, i});
                            }
                        }
                        if (s > 0 && e > 0) {
                            viewingSeriesEpisodes.computeIfAbsent(id, k -> new HashSet<>()).add(s + ":" + e);
                            viewingSeriesUpdated.put(id, Math.max(viewingSeriesUpdated.getOrDefault(id, 0L), at));
                        }
                    }
                }
            }
        }

        List<Map.Entry<String, long[]>> recentEntries = new ArrayList<>(recentSeriesBest.entrySet());
        recentEntries.sort((a, b) -> {
            int cmp = Long.compare(b.getValue()[0], a.getValue()[0]);
            return cmp != 0 ? cmp : Long.compare(a.getValue()[1], b.getValue()[1]);
        });
        List<String> recentWatchedSeriesIds = new ArrayList<>(recentEntries.size());
        for (Map.Entry<String, long[]> entry : recentEntries) {
            recentWatchedSeriesIds.add(entry.getKey());
        }

        Map<String, Set<String>> unmodifiableViewingEpisodes = new HashMap<>(viewingSeriesEpisodes.size());
        for (Map.Entry<String, Set<String>> entry : viewingSeriesEpisodes.entrySet()) {
            unmodifiableViewingEpisodes.put(entry.getKey(), Collections.unmodifiableSet(entry.getValue()));
        }

        return new SyncIndex(
                Collections.unmodifiableList(latestProgress),
                Collections.unmodifiableSet(watchedExact),
                Collections.unmodifiableMap(latestWatchedSeries),
                Collections.unmodifiableMap(latestWatchedEp),
                Collections.unmodifiableList(recentWatchedSeriesIds),
                Collections.unmodifiableList(new ArrayList<>(watchedMovieImdbIds)),
                Collections.unmodifiableMap(unmodifiableViewingEpisodes),
                Collections.unmodifiableMap(viewingSeriesUpdated));
    }

    static long time(String value) {
        if (value == null || value.isEmpty()) return 0;
        try { return Instant.parse(value).toEpochMilli(); } catch (Exception ignored) { return 0; }
    }

    static Map<String, JSONObject> libraryMap(JSONArray libraryRows) {
        Map<String, JSONObject> map = new LinkedHashMap<>();
        if (libraryRows == null) return map;
        for (int i = 0; i < libraryRows.length(); i++) {
            JSONObject row = libraryRows.optJSONObject(i);
            if (row == null) continue;
            String id = row.optString("content_id");
            String type = normalizeType(row.optString("content_type"));
            if (identity(id) && !type.isEmpty()) map.put(type + ":" + id, row);
        }
        return map;
    }

    static List<CatalogItem> libraryItems(JSONArray libraryRows, String type) {
        List<JSONObject> rows = new ArrayList<>();
        if (libraryRows != null) {
            for (int i = 0; i < libraryRows.length(); i++) {
                JSONObject row = libraryRows.optJSONObject(i);
                if (row == null) continue;
                if (!type.equals(normalizeType(row.optString("content_type")))) continue;
                String id = row.optString("content_id");
                String name = row.optString("name").trim();
                if (isImdbId(id) && !name.isEmpty()) rows.add(row);
            }
        }
        rows.sort((a, b) -> Long.compare(b.optLong("added_at"), a.optLong("added_at")));
        List<CatalogItem> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (JSONObject row : rows) {
            String id = row.optString("content_id");
            if (!seen.add(id)) continue;
            try {
                JSONObject norm = new JSONObject()
                        .put("id", id)
                        .put("type", type)
                        .put("name", row.optString("name"))
                        .put("poster", row.optString("poster", ""))
                        .put("description", row.optString("description", ""))
                        .put("releaseInfo", row.optString("release_info", ""))
                        .put("imdbRating", row.isNull("imdb_rating") ? "" : row.optString("imdb_rating", ""))
                        .put("genres", row.optJSONArray("genres") != null ? row.optJSONArray("genres") : new JSONArray())
                        .put("provider", "Nuvio");
                result.add(new CatalogItem(norm));
            } catch (Exception ignored) { }
        }
        return result;
    }

    static List<Lookup> lookups(JSONArray progressRows, JSONArray watchedRows,
            Map<String, JSONObject> libraryByKey, long now) {
        return lookups(index(progressRows, watchedRows, now), libraryByKey);
    }

    static List<Lookup> lookups(SyncIndex index, Map<String, JSONObject> libraryByKey) {
        List<Lookup> result = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        List<JSONObject> latest = index == null ? Collections.emptyList() : index.latestProgress;

        // 1. Prioritize titles missing name/poster in library.
        for (JSONObject row : latest) {
            String type = normalizeType(row.optString("content_type"));
            String id = row.optString("content_id");
            if (!isImdbId(id) || type.isEmpty()) continue;
            String key = type + ":" + id;
            JSONObject lib = libraryByKey.get(key);
            boolean missingMeta = lib == null || lib.optString("name").trim().isEmpty()
                    || lib.optString("poster").trim().isEmpty();
            if (missingMeta && seen.add(key)) {
                result.add(new Lookup(type, id));
                if (result.size() >= MAX_LOOKUPS) return result;
            }
        }
        // 2. Recent series for next-episode and upcoming episode scheduling.
        for (JSONObject row : latest) {
            String type = normalizeType(row.optString("content_type"));
            String id = row.optString("content_id");
            if (!"series".equals(type) || !isImdbId(id)) continue;
            String key = type + ":" + id;
            if (seen.add(key)) {
                result.add(new Lookup(type, id));
                if (result.size() >= MAX_LOOKUPS) return result;
            }
        }
        // 3. Recently watched series not in progress rows.
        if (index != null) {
            for (String id : index.recentWatchedSeriesIds) {
                String key = "series:" + id;
                if (seen.add(key)) {
                    result.add(new Lookup("series", id));
                    if (result.size() >= MAX_LOOKUPS) return result;
                }
            }
        }
        // 4. Followed series from library.
        for (Map.Entry<String, JSONObject> entry : libraryByKey.entrySet()) {
            JSONObject row = entry.getValue();
            if (!"series".equals(normalizeType(row.optString("content_type")))) continue;
            String id = row.optString("content_id");
            if (!isImdbId(id)) continue;
            if (seen.add(entry.getKey())) {
                result.add(new Lookup("series", id));
                if (result.size() >= MAX_LOOKUPS) return result;
            }
        }
        return result;
    }

    static List<Item> build(JSONArray progressRows, JSONArray watchedRows,
            Map<String, JSONObject> libraryByKey, Map<String, JSONObject> metaByKey,
            boolean upcoming, long now) throws Exception {
        return build(index(progressRows, watchedRows, now), libraryByKey, metaByKey, upcoming, now);
    }

    static List<Item> build(SyncIndex index, Map<String, JSONObject> libraryByKey,
            Map<String, JSONObject> metaByKey, boolean upcoming, long now) throws Exception {
        SyncIndex idx = index != null ? index : index(null, null, now);
        Set<String> watchedExact = idx.watchedExact;
        Map<String, Long> latestWatchedSeries = idx.latestWatchedSeries;
        Map<String, int[]> latestWatchedEp = idx.latestWatchedEp;

        List<Item> result = new ArrayList<>();
        Set<String> added = new HashSet<>();

        if (upcoming) {
            Set<String> seriesIds = new HashSet<>(latestWatchedSeries.keySet());
            for (JSONObject row : idx.latestProgress) {
                if ("series".equals(normalizeType(row.optString("content_type")))) {
                    seriesIds.add(row.optString("content_id"));
                }
            }
            for (Map.Entry<String, JSONObject> entry : libraryByKey.entrySet()) {
                if ("series".equals(normalizeType(entry.getValue().optString("content_type")))) {
                    seriesIds.add(entry.getValue().optString("content_id"));
                }
            }
            for (String id : seriesIds) {
                String key = "series:" + id;
                JSONObject meta = metaByKey.get(key);
                if (meta == null) continue;
                JSONObject next = findNextUpcoming(meta.optJSONArray("videos"), now);
                if (next == null) continue;
                Item base = makeBaseItem(id, "series", libraryByKey.get(key), meta,
                        latestWatchedSeries.getOrDefault(id, 0L));
                result.add(base.withEpisode(next, UPCOMING));
            }
        } else {
            for (JSONObject row : idx.latestProgress) {
                String type = normalizeType(row.optString("content_type"));
                String id = row.optString("content_id");
                if (!identity(id) || type.isEmpty()) continue;
                String key = type + ":" + id;
                int s = row.isNull("season") ? 0 : row.optInt("season", 0);
                int e = row.isNull("episode") ? 0 : row.optInt("episode", 0);
                long pos = Math.max(0, row.optLong("position"));
                long dur = Math.max(0, row.optLong("duration"));
                long engaged = row.optLong("last_watched");
                String video = row.optString("video_id", "");

                JSONObject lib = libraryByKey.get(key);
                JSONObject meta = metaByKey.get(key);
                String name = resolveName(id, lib, meta);
                String poster = resolvePoster(lib, meta);

                String exactKey = "movie".equals(type) ? key : (s > 0 && e > 0 ? key + ":" + s + ":" + e : key);
                boolean finished = watchedExact.contains(exactKey) || (dur > 0 && pos >= dur);

                if (!finished && pos > 0) {
                    Item item = new Item(new JSONObject()
                            .put("id", id).put("type", type).put("name", name).put("poster", poster)
                            .put("video", video).put("season", s).put("episode", e)
                            .put("position", pos).put("duration", dur).put("engaged", engaged)
                            .put("kind", PROGRESS));
                    if (item.valid() && added.add(key)) result.add(item);
                } else if ("series".equals(type) && finished && s > 0 && e > 0 && meta != null) {
                    JSONObject nextEp = findNextAired(meta.optJSONArray("videos"), s, e, now);
                    if (nextEp != null) {
                        int ns = nextEp.optInt("season"), ne = nextEp.optInt("episode", nextEp.optInt("number"));
                        if (!watchedExact.contains(key + ":" + ns + ":" + ne)) {
                            Item base = makeBaseItem(id, type, lib, meta, engaged);
                            if (added.add(key)) result.add(base.withEpisode(nextEp, NEXT));
                        }
                    }
                }
            }
            // Offer newly aired next episodes for series only present in watched_items.
            for (Map.Entry<String, int[]> entry : latestWatchedEp.entrySet()) {
                String id = entry.getKey();
                String key = "series:" + id;
                if (added.contains(key)) continue;
                long engaged = latestWatchedSeries.getOrDefault(id, 0L);
                if (engaged > 0 && now - engaged > 90 * DAY) continue;
                JSONObject meta = metaByKey.get(key);
                if (meta == null) continue;
                int[] ep = entry.getValue();
                JSONObject nextEp = findNextAired(meta.optJSONArray("videos"), ep[0], ep[1], now);
                if (nextEp == null) continue;
                int ns = nextEp.optInt("season"), ne = nextEp.optInt("episode", nextEp.optInt("number"));
                if (watchedExact.contains(key + ":" + ns + ":" + ne)) continue;
                long release = time(nextEp.optString("released"));
                int kind = release > engaged && engaged > 0 ? NEW : NEXT;
                Item base = makeBaseItem(id, "series", libraryByKey.get(key), meta, Math.max(engaged, release));
                if (added.add(key)) result.add(base.withEpisode(nextEp, kind));
            }
        }

        result.sort(upcoming
                ? Comparator.comparingLong(i -> i.release)
                : (a, b) -> Long.compare(b.engaged, a.engaged));
        return new ArrayList<>(result.subList(0, Math.min(MAX_ITEMS, result.size())));
    }

    static List<Item> cached(JSONArray values, boolean upcoming, long now) {
        List<Item> result = new ArrayList<>();
        if (values == null) return result;
        for (int i = 0; i < Math.min(MAX_ITEMS, values.length()); i++) {
            JSONObject obj = values.optJSONObject(i);
            if (obj == null) continue;
            Item item = new Item(obj);
            if (item.valid() && (!upcoming || item.release > now)) result.add(item);
        }
        return result;
    }

    static JSONArray json(List<Item> items) throws Exception {
        JSONArray array = new JSONArray();
        for (Item item : items) array.put(item.json());
        return array;
    }

    private static List<JSONObject> latestPerTitle(JSONArray progressRows) {
        Map<String, JSONObject> map = new HashMap<>();
        if (progressRows != null) {
            for (int i = 0; i < progressRows.length(); i++) {
                JSONObject row = progressRows.optJSONObject(i);
                if (row == null) continue;
                String id = row.optString("content_id");
                String type = normalizeType(row.optString("content_type"));
                if (!identity(id) || type.isEmpty()) continue;
                String key = type + ":" + id;
                JSONObject prev = map.get(key);
                if (prev == null || row.optLong("last_watched") >= prev.optLong("last_watched")) {
                    map.put(key, row);
                }
            }
        }
        List<JSONObject> result = new ArrayList<>(map.values());
        result.sort((a, b) -> Long.compare(b.optLong("last_watched"), a.optLong("last_watched")));
        return result;
    }

    private static JSONObject findNextAired(JSONArray values, int season, int episode, long now) {
        if (values == null) return null;
        JSONObject best = null;
        int bestS = Integer.MAX_VALUE;
        int bestE = Integer.MAX_VALUE;
        int limit = Math.min(MAX_EPISODES, values.length());
        for (int i = 0; i < limit; i++) {
            JSONObject ep = values.optJSONObject(i);
            if (ep == null) continue;
            int s = ep.optInt("season");
            int e = ep.optInt("episode", ep.optInt("number"));
            if (s <= 0 || e <= 0) continue;
            if (s < season || (s == season && e <= episode)) continue;
            if (best == null || s < bestS || (s == bestS && e < bestE)) {
                best = ep;
                bestS = s;
                bestE = e;
            }
        }
        if (best == null) return null;
        long rel = time(best.optString("released"));
        return (rel == 0 || rel <= now) ? best : null;
    }

    private static JSONObject findNextUpcoming(JSONArray values, long now) {
        if (values == null) return null;
        JSONObject best = null;
        long bestRel = Long.MAX_VALUE;
        int bestS = Integer.MAX_VALUE;
        int bestE = Integer.MAX_VALUE;
        int limit = Math.min(MAX_EPISODES, values.length());
        for (int i = 0; i < limit; i++) {
            JSONObject ep = values.optJSONObject(i);
            if (ep == null) continue;
            int s = ep.optInt("season");
            int e = ep.optInt("episode", ep.optInt("number"));
            if (s <= 0 || e <= 0) continue;
            long rel = time(ep.optString("released"));
            if (rel <= now) continue;
            if (best == null || rel < bestRel
                    || (rel == bestRel && (s < bestS || (s == bestS && e < bestE)))) {
                best = ep;
                bestRel = rel;
                bestS = s;
                bestE = e;
            }
        }
        return best;
    }

    private static Item makeBaseItem(String id, String type, JSONObject lib, JSONObject meta, long engaged) throws Exception {
        return new Item(new JSONObject()
                .put("id", id)
                .put("type", type)
                .put("name", resolveName(id, lib, meta))
                .put("poster", resolvePoster(lib, meta))
                .put("engaged", engaged));
    }

    private static String resolveName(String id, JSONObject lib, JSONObject meta) {
        if (lib != null) {
            String n = lib.optString("name").trim();
            if (!n.isEmpty()) return n;
        }
        if (meta != null) {
            String n = meta.optString("name").trim();
            if (!n.isEmpty()) return n;
        }
        return id;
    }

    private static String resolvePoster(JSONObject lib, JSONObject meta) {
        if (lib != null) {
            String p = lib.optString("poster").trim();
            if (!p.isEmpty()) return p;
        }
        if (meta != null) {
            String p = meta.optString("poster").trim();
            if (!p.isEmpty()) return p;
        }
        return "";
    }

    static String normalizeType(String raw) {
        if (raw == null) return "";
        String lower = raw.trim().toLowerCase(java.util.Locale.ROOT);
        if ("movie".equals(lower) || "movies".equals(lower)) return "movie";
        if ("series".equals(lower) || "show".equals(lower) || "shows".equals(lower) || "tv".equals(lower)) return "series";
        return "";
    }
}
