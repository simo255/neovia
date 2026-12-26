package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CompletionService;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

/** Optional public candidates. Only the user's own TMDB read token goes to the TMDB API. */
final class TmdbCatalog {
    static final long DEADLINE_MS = 15_000L;
    static final int MAX_DETAILS = 10;

    interface JsonFetcher {
        JSONObject get(URI uri) throws Exception;
    }

    private final String token;
    private final File directory;
    private final JsonFetcher fetcher;

    TmdbCatalog(String token, File directory) {
        this(token, directory, null);
    }

    TmdbCatalog(String token, File directory, JsonFetcher fetcher) {
        this.token = validToken(token) ? token : "";
        this.directory = directory;
        this.fetcher = fetcher;
    }

    static boolean validToken(String value) { return value != null && value.length() >= 20 && value.length() <= 4096 && value.matches("[A-Za-z0-9._~-]+"); }
    boolean configured() { return !token.isEmpty(); }

    static String mediaType(String type) { return "series".equals(type) ? "tv" : "movie"; }
    static String requestLanguage() { return "fr".equals(Locale.getDefault().getLanguage()) ? "fr-CA" : "en-US"; }

    List<CatalogItem> items(String type, LocalDate today) {
        return items(type, today, null);
    }

    List<CatalogItem> items(String type, LocalDate today, ExecutorService fetchPool) {
        List<CatalogItem> result = new ArrayList<>();
        if (!configured()) return result;
        String media = mediaType(type);
        String language = requestLanguage();
        long deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(DEADLINE_MS);
        ExecutorService ownedPool = null;
        List<Future<DetailResult>> futures = new ArrayList<>();
        try {
            JSONArray entries = discoverEntries(type, today, language);
            int count = Math.min(MAX_DETAILS, entries.length());
            CatalogItem[] ordered = new CatalogItem[count];
            List<int[]> uncached = new ArrayList<>();
            long[] ids = new long[count];
            directory.mkdirs();
            for (int i = 0; i < count; i++) {
                JSONObject entry = entries.optJSONObject(i);
                long id = entry == null ? 0 : entry.optLong("id");
                if (id <= 0) continue;
                ids[i] = id;
                CatalogItem cached = readCached(media, id, language);
                if (cached != null) {
                    ordered[i] = cached;
                } else {
                    uncached.add(new int[]{i});
                }
            }
            if (!uncached.isEmpty() && remainingMillis(deadlineNanos) > 0) {
                ExecutorService pool = fetchPool;
                if (pool == null) {
                    ownedPool = Executors.newFixedThreadPool(Math.min(4, uncached.size()));
                    pool = ownedPool;
                }
                CompletionService<DetailResult> completion = new ExecutorCompletionService<>(pool);
                for (int[] slot : uncached) {
                    int index = slot[0];
                    long id = ids[index];
                    futures.add(completion.submit(() -> new DetailResult(index, fetchAndCacheDetail(type, media, id, language))));
                }
                int pending = futures.size();
                while (pending > 0) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    long remaining = remainingMillis(deadlineNanos);
                    if (remaining <= 0) break;
                    Future<DetailResult> done = completion.poll(remaining, TimeUnit.MILLISECONDS);
                    if (done == null) break;
                    pending--;
                    try {
                        DetailResult detail = done.get();
                        if (detail != null && detail.item != null) ordered[detail.index] = detail.item;
                    } catch (ExecutionException ignored) { }
                }
                cancelAll(futures);
            }
            for (CatalogItem item : ordered) {
                if (item != null && item.id.matches("tt[0-9]+")) result.add(item);
            }
            trimCache();
        } catch (InterruptedException interrupted) {
            cancelAll(futures);
            Thread.currentThread().interrupt();
        } catch (Exception ignored) { /* Existing Cinemeta candidates remain available. Never log token or headers. */ }
        finally {
            cancelAll(futures);
            if (ownedPool != null) ownedPool.shutdownNow();
        }
        return result;
    }

    JSONArray discoverEntries(String type, LocalDate today, String language) throws Exception {
        JSONObject response = fetch(discover(mediaType(type), today, language));
        return response.getJSONArray("results");
    }

    CatalogItem readCached(String media, long id, String language) {
        File file = cacheFile(media, id, language);
        if (file.isFile() && file.length() <= 64_000 && System.currentTimeMillis() - file.lastModified() < 7 * 86_400_000L) {
            try {
                return new CatalogItem(new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8)));
            } catch (Exception ignored) { }
        }
        return null;
    }

    CatalogItem fetchAndCacheDetail(String type, String media, long id, String language) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        CatalogItem item = fromDetails(type, fetch(detailUri(media, id, language)));
        if (item != null) {
            directory.mkdirs();
            File file = cacheFile(media, id, language);
            Files.write(file.toPath(), item.json().toString().getBytes(StandardCharsets.UTF_8));
        }
        return item;
    }

    static URI detailUri(String media, long id, String language) {
        return URI.create("https://api.themoviedb.org/3/" + media + "/" + id
                + "?append_to_response=external_ids&language=" + language);
    }

    private File cacheFile(String media, long id, String language) {
        return new File(directory, media + "-" + id + "-" + language + ".json");
    }

    private static long remainingMillis(long deadlineNanos) {
        return TimeUnit.NANOSECONDS.toMillis(deadlineNanos - System.nanoTime());
    }

    private static void cancelAll(List<Future<DetailResult>> futures) {
        for (Future<DetailResult> future : futures) {
            if (!future.isDone()) future.cancel(true);
        }
    }

    private static final class DetailResult {
        final int index;
        final CatalogItem item;
        DetailResult(int index, CatalogItem item) {
            this.index = index;
            this.item = item;
        }
    }

    static URI discover(String media, LocalDate today, String language) {
        String date = "tv".equals(media) ? "first_air_date" : "primary_release_date";
        return URI.create("https://api.themoviedb.org/3/discover/" + media + "?include_adult=false&sort_by=popularity.desc"
                + "&" + date + ".gte=" + (today.getYear() - 2) + "-01-01&" + date + ".lte=" + today
                + "&vote_count.gte=10&page=1&language=" + language);
    }
    static CatalogItem fromDetails(String type, JSONObject data) throws Exception {
        JSONObject external = data.optJSONObject("external_ids");
        String imdb = data.optString("imdb_id", external == null ? "" : external.optString("imdb_id"));
        String date = data.optString("series".equals(type) ? "first_air_date" : "release_date");
        String name = data.optString("series".equals(type) ? "name" : "title");
        if (!imdb.matches("tt[0-9]+") || date.length() != 10 || name.trim().isEmpty()) return null;
        try { LocalDate.parse(date); } catch (Exception ignored) { return null; }
        String path = data.optString("poster_path");
        String poster = path.matches("/[A-Za-z0-9_-]+\\.(jpg|png|webp)") ? "https://image.tmdb.org/t/p/w342" + path : "";
        JSONArray names = new JSONArray(), genres = data.optJSONArray("genres");
        if (genres != null) for (int i = 0; i < Math.min(8, genres.length()); i++) {
            JSONObject genre = genres.optJSONObject(i); if (genre != null) names.put(genre.optString("name"));
        }
        return new CatalogItem(new JSONObject().put("id", imdb).put("type", type)
                .put("name", name)
                .put("year", date.substring(0, 4)).put("released", date + "T00:00:00Z")
                .put("poster", poster).put("description", data.optString("overview")).put("genres", names).put("provider", "TMDb"));
    }

    private JSONObject fetch(URI uri) throws Exception {
        if (fetcher != null) return fetcher.get(uri);
        return get(uri);
    }

    private JSONObject get(URI uri) throws Exception {
        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
        if (!CatalogEndpoint.tmdbApi(uri)) throw new Exception("Invalid TMDB endpoint");
        HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
        connection.setInstanceFollowRedirects(false); connection.setConnectTimeout(3_000); connection.setReadTimeout(5_000);
        connection.setRequestProperty("Authorization", "Bearer " + token);
        connection.setRequestProperty("Accept", "application/json");
        try {
            if (connection.getResponseCode() != 200) throw new Exception("TMDB unavailable");
            try (InputStream in = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[8192]; int count;
                while ((count = in.read(buffer)) != -1) {
                    if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                    if (out.size() + count > 1_000_000) throw new Exception("Response too large");
                    out.write(buffer, 0, count);
                }
                return new JSONObject(new String(out.toByteArray(), StandardCharsets.UTF_8));
            }
        } finally { connection.disconnect(); }
    }

    synchronized void trimCache() {
        File[] files = directory.listFiles(); if (files == null) return;
        java.util.Arrays.sort(files, java.util.Comparator.comparingLong(File::lastModified));
        for (int i = 0; i < files.length - 300; i++) files[i].delete();
    }
}
