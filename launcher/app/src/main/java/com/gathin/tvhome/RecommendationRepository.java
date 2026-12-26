package com.gathin.tvhome;

import android.content.Context;
import android.content.ContentResolver;
import android.net.Uri;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;

/** Independent read-only feeds: synced Nuvio addon catalogs + public Cinemeta/TMDB discovery. */
final class RecommendationRepository {
    static final int NUVIO_CATALOGS = CatalogSource.NUVIO_CATALOGS,
            LIBRARY = CatalogSource.LIBRARY,
            TRENDING = CatalogSource.TRENDING,
            RECENT = CatalogSource.RECENT;
    static final long REFRESH_MS = CatalogRefresh.INTERVAL_MS;
    private static final String POPULAR_BASE = "https://v3-cinemeta.strem.io/";
    private static final String POPULAR_ACCOUNT = "cinemeta-popular-v1";
    private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();

    static final class Feed {
        final File cache;
        List<CatalogItem> movies = new ArrayList<>(), shows = new ArrayList<>();
        final CatalogRanking movieRanking = new CatalogRanking(), showRanking = new CatalogRanking();
        final CatalogRefresh refresh = new CatalogRefresh();
        long syncedAt, lastAttempt;
        boolean loading;
        int error;
        Feed(File cache) { this.cache = cache; }
    }

    interface Listener { void changed(int source); }

    private final File posterDir;
    private final RecommendationFeedback feedback;
    private final FeedbackSync feedbackSync;
    private final JSONArray completed, reviewed, positives;
    private JSONArray observed = new JSONArray();
    private JSONArray observedPositives = new JSONArray();
    private final Set<String> observedMovies = new HashSet<>();
    private Set<String> completedShows = Collections.emptySet();
    private final boolean enhanced;
    private final android.content.SharedPreferences preferences;
    private final TmdbCatalog tmdb;
    private final ContentResolver resolver;
    private final Feed[] feeds = new Feed[CatalogSource.COUNT];
    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService worker = Executors.newSingleThreadExecutor();
    private final ExecutorService publicWorker = Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor images = (ThreadPoolExecutor) Executors.newFixedThreadPool(4);
    private final ThreadPoolExecutor downloads = (ThreadPoolExecutor) Executors.newFixedThreadPool(4);
    private volatile int posterGeneration;
    private volatile int posterWidth = 300, posterHeight = 450;
    private long posterBytes = -1;
    private RecommendationTaste rankedTaste;
    private final LruCache<String, Bitmap> bitmaps = new LruCache<String, Bitmap>(
            PosterSampling.cacheBytes(Runtime.getRuntime().maxMemory())) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
    };
    private final Set<String> watchedMovies = new HashSet<>(), watchedShows = new HashSet<>();
    private List<String> nuvioAddonBases = Collections.emptyList();
    private String fingerprint = "";
    private volatile boolean closed;
    private Listener listener;

    void posterTarget(int widthPx, int heightPx) { posterWidth = widthPx; posterHeight = heightPx; }
    void trimMemory() { bitmaps.evictAll(); }

    RecommendationRepository(Context context) {
        resolver = context.getApplicationContext().getContentResolver();
        posterDir = new File(context.getCacheDir(), "posters");
        posterDir.mkdirs();
        feeds[NUVIO_CATALOGS] = new Feed(new File(context.getFilesDir(), "nuvio-catalogs-cache.json"));
        feeds[LIBRARY] = new Feed(new File(context.getFilesDir(), "nuvio-library-cache.json"));
        feeds[TRENDING] = new Feed(new File(context.getFilesDir(), "trending-cache.json"));
        feeds[RECENT] = new Feed(new File(context.getFilesDir(), "recent-cache.json"));
        JSONObject options = new JSONObject();
        try {
            options = readJson(new File(context.getFilesDir(), "recommendations-config.json"));
            addIds(watchedMovies, options.optJSONArray("watched_movie_ids"));
            addIds(watchedShows, options.optJSONArray("watched_series_ids"));
        } catch (Exception ignored) { }
        JSONObject profile = options.optJSONObject("taste_profile");
        completed = profile != null && profile.optInt("schema") == 1 && profile.optJSONArray("completed") != null
                ? profile.optJSONArray("completed") : new JSONArray();
        reviewed = profile != null && profile.optInt("schema") == 1 ? profile.optJSONArray("viewing") : null;
        positives = profile != null && profile.optInt("schema") == 1 ? profile.optJSONArray("positives") : null;
        JSONObject tuning = options.optJSONObject("recommendation_options");
        enhanced = tuning != null && tuning.optBoolean("enhanced", false);
        preferences = context.getSharedPreferences("discovery", 0);
        feedback = new RecommendationFeedback(new File(context.getFilesDir(), "recommendation-feedback.json"), fingerprint);
        feedbackSync = new FeedbackSync(context, message -> {
            if (message == R.string.reco_sync_done && !closed) publish(NUVIO_CATALOGS);
        });
        tmdb = new TmdbCatalog(options.optString("tmdb_read_token"), new File(context.getCacheDir(), "tmdb"));
        loadPublicCaches();
    }

    private void loadPublicCaches() {
        for (int source : new int[]{TRENDING, RECENT}) {
            Feed feed = feeds[source];
            try {
                JSONObject cache = readJson(feed.cache);
                if (!CatalogItem.cacheMatches(cache, account(source), source)) continue;
                feed.movies = CatalogItem.parse(cache.getJSONArray("movies"), "movie", false, watchedMovies);
                feed.shows = CatalogItem.parse(cache.getJSONArray("shows"), "series", false, watchedShows);
                feed.syncedAt = cache.optLong("synced_at");
            } catch (Exception ignored) { }
        }
    }

    void setNuvioAddons(List<String> bases, String accountFingerprint) {
        List<String> next = bases == null ? Collections.emptyList() : new ArrayList<>(bases);
        String nextFp = accountFingerprint == null ? "" : accountFingerprint;
        boolean accountChanged = !nextFp.equals(fingerprint);
        boolean listChanged = !next.equals(nuvioAddonBases);
        fingerprint = nextFp;
        nuvioAddonBases = next;
        Feed feed = feeds[NUVIO_CATALOGS];
        if (accountChanged) {
            feed.movies = new ArrayList<>();
            feed.shows = new ArrayList<>();
            feed.syncedAt = 0;
            feed.error = 0;
            feed.refresh.reset();
            if (!nextFp.isEmpty()) {
                try {
                    JSONObject cache = readJson(feed.cache);
                    if (CatalogItem.cacheMatches(cache, account(NUVIO_CATALOGS), NUVIO_CATALOGS)) {
                        feed.movies = CatalogItem.parse(cache.getJSONArray("movies"), "movie", false, Collections.emptySet());
                        feed.shows = CatalogItem.parse(cache.getJSONArray("shows"), "series", false, Collections.emptySet());
                        feed.syncedAt = cache.optLong("synced_at");
                    }
                } catch (Exception ignored) { }
            }
            rankedTaste = null;
            publish(NUVIO_CATALOGS);
        }
        if ((accountChanged || listChanged) && !next.isEmpty()) {
            refresh(NUVIO_CATALOGS, true);
        }
    }

    boolean configured() { return !fingerprint.isEmpty() && !nuvioAddonBases.isEmpty(); }
    boolean hasNuvioAddons() { return !nuvioAddonBases.isEmpty(); }
    boolean enhanced() { return enhanced; }
    boolean recentOnly() { return !enhanced || preferences.getBoolean("recent_only", true); }
    void togglePeriod() { preferences.edit().putBoolean("recent_only", !recentOnly()).apply(); }

    void observe(JSONObject values) {
        observed = values != null && values.optJSONArray("series") != null ? values.optJSONArray("series") : new JSONArray();
        observedPositives = values != null && values.optJSONArray("movies") != null ? values.optJSONArray("movies") : new JSONArray();
        observedMovies.clear();
        observedMovies.addAll(NuvioViewing.movieIds(values));
        completedShows = completedShowIds();
        rankedTaste = null;
        publish(NUVIO_CATALOGS);
        publish(RECENT);
        publish(TRENDING);
    }

    Feed feed(int source) {
        Feed stored = feeds[source];
        Feed feed = new Feed(stored.cache);
        if (stored == null) return feed;
        RecommendationTaste taste = taste();
        java.time.LocalDate today = java.time.LocalDate.now();
        List<CatalogItem> rankedMovies = stored.movieRanking.apply(stored.movies, source, today, taste, recentOnly());
        List<CatalogItem> rankedShows = stored.showRanking.apply(stored.shows, source, today, taste, recentOnly());
        if (!observedMovies.isEmpty()) {
            List<CatalogItem> filtered = new ArrayList<>();
            for (CatalogItem item : rankedMovies) if (!observedMovies.contains(item.id)) filtered.add(item);
            rankedMovies = filtered;
        }
        if (!completedShows.isEmpty()) {
            List<CatalogItem> filtered = new ArrayList<>();
            for (CatalogItem item : rankedShows) if (!completedShows.contains(item.id)) filtered.add(item);
            rankedShows = filtered;
        }
        feed.movies = rankedMovies;
        feed.shows = rankedShows;
        feed.syncedAt = stored.syncedAt;
        feed.lastAttempt = stored.lastAttempt;
        feed.loading = stored.loading;
        feed.error = stored.error;
        return feed;
    }

    private Set<String> completedShowIds() {
        Set<String> done = new HashSet<>();
        for (int i = 0; i < observed.length(); i++) {
            JSONObject record = observed.optJSONObject(i);
            if (record == null) continue;
            if (SeasonViewing.evaluate(record).complete) done.add(record.optString("id"));
        }
        return done;
    }

    private RecommendationTaste taste() {
        if (rankedTaste == null) {
            if (!enhanced) {
                rankedTaste = new RecommendationTaste(completed, feedback.entries());
            } else {
                Set<String> movies = new HashSet<>(watchedMovies);
                movies.addAll(observedMovies);
                java.util.Map<String, JSONObject> movieSignals = DiscoveryTaste.records(positives);
                for (java.util.Map.Entry<String, JSONObject> entry : DiscoveryTaste.records(observedPositives).entrySet()) {
                    movieSignals.putIfAbsent(entry.getKey(), entry.getValue());
                }
                rankedTaste = new RecommendationTaste(completed, feedback.entries(),
                        new JSONArray(currentViewing().values()), new JSONArray(movieSignals.values()), movies);
            }
        }
        return rankedTaste;
    }

    boolean learned() { return taste().learned(); }

    private java.util.Map<String, JSONObject> currentViewing() {
        java.util.Map<String, JSONObject> seasons = DiscoveryTaste.records(reviewed);
        for (java.util.Map.Entry<String, JSONObject> entry : DiscoveryTaste.records(observed).entrySet()) {
            JSONObject previous = seasons.get(entry.getKey());
            seasons.put(entry.getKey(), previous == null ? entry.getValue() : SeasonViewing.mergeProgress(previous, entry.getValue()));
        }
        return seasons;
    }

    boolean choose(CatalogItem item, String decision) {
        JSONArray seasons = null;
        if ("series".equals(item.type) && RecommendationTaste.completion(decision)) {
            try {
                JSONObject state = currentViewing().get(RecommendationTaste.key(item.type, item.id));
                if (state != null && state.optJSONArray("seasons") != null) {
                    seasons = new JSONArray();
                    JSONArray values = state.getJSONArray("seasons");
                    for (int i = 0; i < values.length(); i++) {
                        JSONObject season = new JSONObject(values.getJSONObject(i).toString());
                        if (season.optInt("aired") > 0 && season.optInt("future") == 0) {
                            seasons.put(season.put("status", "watched"));
                        }
                    }
                }
            } catch (Exception ignored) { seasons = null; }
        }
        boolean saved = feedback.choose(item, decision, seasons);
        if (saved) {
            rankedTaste = null;
            try {
                feedbackSync.choice(new JSONObject()
                        .put("id", item.id)
                        .put("type", item.type)
                        .put("name", item.name)
                        .put("decision", decision)
                        .put("seasons", seasons));
            } catch (Exception ignored) { }
        }
        return saved;
    }

    boolean feedbackSyncEnabled() { return feedbackSync.enabled(); }
    int feedbackSyncMessage() { return feedbackSync.statusMessage(); }
    void toggleFeedbackSync() {
        if (feedbackSync.enabled()) feedbackSync.disable();
        else feedbackSync.enable(feedback.entries());
    }
    void retryFeedbackSync() { feedbackSync.retry(); }
    boolean resetFeedback() {
        boolean saved = feedback.reset();
        if (saved) {
            rankedTaste = null;
            feedbackSync.cancelPending();
        }
        return saved;
    }

    static boolean hasTmdb(Feed feed) {
        for (CatalogItem item : feed.movies) if ("TMDb".equals(item.provider)) return true;
        for (CatalogItem item : feed.shows) if ("TMDb".equals(item.provider)) return true;
        return false;
    }

    String account(int source) {
        if (source == RECENT) return (enhanced ? "cinemeta-discovery-v2-" : "cinemeta-recent-v3-") + java.time.LocalDate.now().getYear();
        if (source == TRENDING) return POPULAR_ACCOUNT;
        return "nuvio-" + fingerprint;
    }

    void listen(Listener listener) { this.listener = listener; }
    private void publish(int source) { if (!closed && listener != null) listener.changed(source); }

    void refresh(int source, boolean force) {
        if (!CatalogSource.networkFeed(source)) return;
        Feed feed = feeds[source];
        long now = System.currentTimeMillis();
        if (closed || (!CatalogSource.publicFeed(source) && !configured()) || feed.loading) return;
        if (!feed.refresh.due(force, now, android.os.SystemClock.elapsedRealtime(), feed.syncedAt)) return;
        feed.loading = true;
        feed.lastAttempt = now;
        feed.error = 0;
        publish(source);
        List<CatalogItem> previousMovies = new ArrayList<>(feed.movies);
        List<CatalogItem> previousShows = new ArrayList<>(feed.shows);
        List<String> addonsSnapshot = new ArrayList<>(nuvioAddonBases);
        (CatalogSource.publicFeed(source) ? publicWorker : worker).execute(() -> {
            try {
                List<CatalogItem> movies;
                List<CatalogItem> shows;
                if (source == NUVIO_CATALOGS) {
                    List<CatalogItem>[] merged = fetchNuvioAddons(addonsSnapshot);
                    movies = merged[0];
                    shows = merged[1];
                } else if (source == RECENT) {
                    movies = recent("movie", previousMovies);
                    shows = recent("series", previousShows);
                } else {
                    movies = CatalogItem.parse(catalog(POPULAR_BASE, "movie", "top"), "movie", false, Collections.emptySet());
                    shows = CatalogItem.parse(catalog(POPULAR_BASE, "series", "top"), "series", false, Collections.emptySet());
                }
                long at = System.currentTimeMillis();
                JSONObject cache = new JSONObject()
                        .put("account", account(source))
                        .put("source", source)
                        .put("synced_at", at)
                        .put("movies", CatalogItem.json(movies))
                        .put("shows", CatalogItem.json(shows));
                writeAtomic(feed.cache, cache.toString().getBytes(StandardCharsets.UTF_8));
                main.post(() -> {
                    if (closed) return;
                    rankedTaste = null;
                    feed.movies = movies;
                    feed.shows = shows;
                    feed.syncedAt = at;
                    feed.refresh.succeeded(android.os.SystemClock.elapsedRealtime());
                    feed.error = 0;
                    feed.loading = false;
                    publish(source);
                });
            } catch (Exception failure) {
                final int status = failure instanceof StatusException ? ((StatusException) failure).status : -1;
                main.post(() -> {
                    if (!closed) {
                        feed.refresh.failed(android.os.SystemClock.elapsedRealtime(), status);
                        feed.loading = false;
                        feed.error = status;
                        publish(source);
                    }
                });
            }
        });
    }

    @SuppressWarnings("unchecked")
    private List<CatalogItem>[] fetchNuvioAddons(List<String> bases) throws Exception {
        List<CatalogItem> movies = new ArrayList<>();
        List<CatalogItem> shows = new ArrayList<>();
        long deadline = android.os.SystemClock.elapsedRealtime() + 60_000L;
        int succeeded = 0;
        Exception lastError = null;
        for (String base : bases) {
            if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            if (android.os.SystemClock.elapsedRealtime() >= deadline) break;
            try {
                JSONObject manifest = new JSONObject(NuvioApi.addonJson(base + "manifest.json", 512_000));
                String addonName = manifest.optString("name", "").trim();
                for (String type : new String[]{"movie", "series"}) {
                    for (String catalogId : NuvioAddons.catalogs(manifest, type)) {
                        if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedException();
                        if (android.os.SystemClock.elapsedRealtime() >= deadline) break;
                        try {
                            JSONObject response = new JSONObject(NuvioApi.addonJson(
                                    base + "catalog/" + type + "/" + catalogId + ".json", 2_000_000));
                            List<CatalogItem> parsed = CatalogItem.parse(CatalogItem.metas(response), type, false, Collections.emptySet());
                            if (!addonName.isEmpty()) {
                                List<CatalogItem> labeled = new ArrayList<>(parsed.size());
                                for (CatalogItem item : parsed) {
                                    if (item.provider.isEmpty()) {
                                        labeled.add(new CatalogItem(item.json().put("provider", addonName)));
                                    } else {
                                        labeled.add(item);
                                    }
                                }
                                parsed = labeled;
                            }
                            if ("movie".equals(type)) movies = NuvioAddons.merge(movies, parsed, NuvioAddons.MAX_ITEMS_PER_TYPE);
                            else shows = NuvioAddons.merge(shows, parsed, NuvioAddons.MAX_ITEMS_PER_TYPE);
                            succeeded++;
                        } catch (Exception e) { lastError = e; }
                    }
                }
            } catch (Exception e) { lastError = e; }
        }
        if (succeeded == 0 && lastError != null) throw lastError;
        return new List[]{movies, shows};
    }

    private JSONArray catalog(String origin, String type, String name) throws Exception {
        JSONObject response = new JSONObject(new String(download(origin + "catalog/" + type + "/" + name + ".json",
                2_000_000, POPULAR_BASE.equals(origin) ? 1 : 0), StandardCharsets.UTF_8));
        return CatalogItem.metas(response);
    }

    private List<CatalogItem> recent(String type, List<CatalogItem> previous) throws Exception {
        if (enhanced) {
            List<List<CatalogItem>> pages = new ArrayList<>();
            long deadline = android.os.SystemClock.elapsedRealtime() + 60_000;
            Exception failure = null;
            java.time.LocalDate today = java.time.LocalDate.now();
            for (String path : CinemetaDiscovery.paths(type, today.getYear(), today.getDayOfYear())) {
                if (closed || Thread.currentThread().isInterrupted()) throw new InterruptedException();
                if (android.os.SystemClock.elapsedRealtime() >= deadline) break;
                try {
                    pages.add(CatalogItem.parse(catalog(POPULAR_BASE, type, path), type, false, Collections.emptySet()));
                } catch (Exception e) { failure = e; }
            }
            if (pages.isEmpty()) throw failure == null ? new Exception() : failure;
            return CinemetaDiscovery.retain(CinemetaDiscovery.merge(pages), previous);
        }
        List<CatalogItem> items = new ArrayList<>();
        int currentYear = java.time.LocalDate.now().getYear();
        for (int year : new int[]{currentYear, currentYear - 1, currentYear - 2}) {
            JSONArray metas = catalog(POPULAR_BASE, type, "year/genre=" + year);
            items.addAll(CatalogItem.parse(metas, type, false, Collections.emptySet()));
        }
        items.addAll(tmdb.items(type, java.time.LocalDate.now()));
        return CatalogDiscovery.recent(items, java.time.LocalDate.now());
    }

    private static void addIds(Set<String> ids, JSONArray values) {
        if (values == null) return;
        for (int i = 0; i < values.length(); i++) {
            String id = values.optString(i);
            if (id.matches("tt[0-9]+")) ids.add(id);
        }
    }

    private static JSONObject readJson(File file) throws Exception {
        if (file.length() > 2_000_000) throw new Exception();
        return new JSONObject(new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
    }

    private static void writeAtomic(File file, byte[] bytes) throws Exception {
        android.util.AtomicFile atomic = new android.util.AtomicFile(file);
        FileOutputStream stream = atomic.startWrite();
        try {
            stream.write(bytes);
            atomic.finishWrite(stream);
        } catch (Exception e) {
            atomic.failWrite(stream);
            throw e;
        }
    }

    private static final class StatusException extends Exception {
        final int status;
        StatusException(int status) { this.status = status; }
    }

    private static byte[] download(String address, int maxBytes, int redirectPolicy) throws Exception {
        for (int redirects = 0; redirects <= 2; redirects++) {
            URI uri = URI.create(address);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) throw new Exception();
            if (redirectPolicy == 0 && !CatalogEndpoint.publicAddonHttps(uri)) throw new Exception();
            if (redirectPolicy == 1 && !CatalogEndpoint.publicCinemeta(uri)) throw new Exception();
            if (redirectPolicy == 2 && !CatalogEndpoint.publicPoster(uri)) throw new Exception();
            HttpURLConnection connection = (HttpURLConnection) uri.toURL().openConnection();
            connection.setConnectTimeout(12_000);
            connection.setReadTimeout(18_000);
            connection.setRequestProperty("User-Agent", "Neovia/2.40");
            connection.setInstanceFollowRedirects(false);
            try {
                int status = connection.getResponseCode();
                if (redirectPolicy != 0 && redirects < 2
                        && (status == 301 || status == 302 || status == 303 || status == 307 || status == 308)) {
                    String location = connection.getHeaderField("Location");
                    if (location == null) throw new Exception();
                    address = uri.resolve(location).toString();
                    continue;
                }
                if (status != 200) throw new StatusException(status);
                try (InputStream input = connection.getInputStream(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
                    byte[] buf = new byte[8192];
                    int count;
                    while ((count = input.read(buf)) != -1) {
                        if (out.size() + count > maxBytes) throw new Exception();
                        out.write(buf, 0, count);
                    }
                    return out.toByteArray();
                }
            } finally {
                connection.disconnect();
            }
        }
        throw new Exception();
    }

    void beginPosterBatch() {
        posterGeneration++;
        images.getQueue().clear();
        downloads.getQueue().clear();
    }

    void poster(String address, ImageView view) {
        artwork(address, view, posterWidth, posterHeight, false, 1f, false);
    }

    void localPoster(String address, ImageView view) {
        artwork(address, view, posterWidth, posterHeight, false, 1f, true);
    }

    void artwork(String address, ImageView view, int width, int height) {
        artwork(address, view, width, height, false, 1f, false);
    }

    void artwork(String address, ImageView view, int width, int height, boolean fade, float targetAlpha) {
        artwork(address, view, width, height, fade, targetAlpha, false);
    }

    private void artwork(String address, ImageView view, int width, int height, boolean fade, float targetAlpha, boolean allowLocalContent) {
        if (closed) return;
        String safeAddress = address == null ? "" : address;
        if (!allowLocalContent && safeAddress.startsWith("content://")) safeAddress = "";
        PosterRequest previous = view.getTag() instanceof PosterRequest ? (PosterRequest) view.getTag() : null;
        if (!safeAddress.isEmpty() && previous != null
                && previous.reusable(safeAddress, posterGeneration, view.getDrawable() != null)) return;
        PosterRequest request = new PosterRequest(safeAddress, posterGeneration);
        view.setTag(request);
        if (safeAddress.isEmpty()) { view.setImageDrawable(null); return; }
        Bitmap ready = bitmaps.get(safeAddress);
        if (ready != null) {
            view.animate().cancel();
            if (fade) {
                view.setAlpha(0f);
                view.setImageBitmap(ready);
                view.animate().alpha(targetAlpha).setDuration(140).start();
            } else {
                view.setImageBitmap(ready);
            }
            return;
        }
        if (!fade) view.setImageDrawable(null);
        images.execute(() -> loadPoster(request, view, false, width, height, fade, targetAlpha, allowLocalContent));
    }

    private void loadPoster(PosterRequest request, ImageView view, boolean network, int width, int height, boolean fade, float targetAlpha, boolean allowLocalContent) {
        String address = request.address;
        int generation = request.generation;
        try {
            if (closed || generation != posterGeneration) return;
            File file = new File(posterDir, hash(address));
            byte[] data = null;
            if (!network) {
                if (file.isFile()) try (InputStream input = new java.io.FileInputStream(file)) {
                    data = PosterData.read(input);
                } catch (Exception invalidCache) { discardPoster(file); }
            } else {
                if (address.startsWith("content://")) {
                    if (!allowLocalContent) throw new Exception();
                    try (InputStream input = resolver.openInputStream(Uri.parse(address))) {
                        data = PosterData.read(input);
                    }
                } else {
                    data = download(address, PosterData.MAX_BYTES, CatalogEndpoint.publicPoster(URI.create(address)) ? 2 : 0);
                }
            }
            if (closed || generation != posterGeneration) return;
            Bitmap bitmap = data == null ? null : decodePoster(data, width, height);
            if (bitmap == null) {
                if (!network) {
                    discardPoster(file);
                    downloads.execute(() -> loadPoster(request, view, true, width, height, fade, targetAlpha, allowLocalContent));
                } else request.failed();
                return;
            }
            if (closed || generation != posterGeneration) {
                if (bitmap.getConfig() != Bitmap.Config.HARDWARE) bitmap.recycle();
                return;
            }
            if (network) {
                try { savePoster(file, data); } catch (Exception ignored) { }
            } else file.setLastModified(System.currentTimeMillis());
            bitmaps.put(address, bitmap);
            main.post(() -> {
                if (!closed && generation == posterGeneration && view.getTag() == request) {
                    if (fade) {
                        view.animate().cancel();
                        view.setAlpha(0f);
                        view.setImageBitmap(bitmap);
                        view.animate().alpha(targetAlpha).setDuration(140).start();
                    } else {
                        view.setImageBitmap(bitmap);
                    }
                }
            });
        } catch (Exception ignored) {
            request.failed();
        }
    }

    private static Bitmap decodePoster(byte[] data, int width, int height) {
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(data, 0, data.length, bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null;
            BitmapFactory.Options options = new BitmapFactory.Options();
            options.inPreferredConfig = Bitmap.Config.RGB_565;
            options.inSampleSize = PosterSampling.sampleSize(bounds.outWidth, bounds.outHeight, width, height);
            int sampledWidth = bounds.outWidth / options.inSampleSize;
            if (width > 0 && sampledWidth > width) {
                options.inScaled = true;
                options.inDensity = sampledWidth;
                options.inTargetDensity = width;
            }
            Bitmap decoded = BitmapFactory.decodeByteArray(data, 0, data.length, options);
            if (decoded == null) return null;
            // Store posters as GPU-backed hardware bitmaps so rendering avoids repeated software uploads.
            Bitmap gpu = decoded.copy(Bitmap.Config.HARDWARE, false);
            if (gpu == null) return decoded;
            decoded.recycle();
            return gpu;
        } catch (RuntimeException invalidImage) { return null; }
    }

    private void discardPoster(File file) {
        synchronized (posterDir) {
            long size = file.length();
            if (file.delete() && posterBytes >= 0) posterBytes -= size;
        }
    }

    private void savePoster(File file, byte[] data) throws Exception {
        synchronized (posterDir) {
            if (posterBytes < 0) {
                posterBytes = 0;
                File[] initial = posterDir.listFiles();
                if (initial != null) for (File f : initial) posterBytes += f.length();
            }
            long previous = file.isFile() ? file.length() : 0;
            writeAtomic(file, data);
            posterBytes += data.length - previous;
            if (posterBytes > 12_000_000) {
                File[] files = posterDir.listFiles();
                if (files != null) {
                    java.util.Arrays.sort(files, java.util.Comparator.comparingLong(File::lastModified));
                    long[] sizes = new long[files.length];
                    long total = 0;
                    for (int i = 0; i < files.length; i++) { sizes[i] = files[i].length(); total += sizes[i]; }
                    int count = PosterSampling.evictions(sizes, total, 9_000_000);
                    for (int i = 0; i < count; i++) files[i].delete();
                    posterBytes = 0;
                    for (File f : files) posterBytes += f.length();
                }
            }
        }
    }

    private static String hash(String text) throws Exception {
        byte[] bytes = MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
        char[] hex = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            hex[i * 2] = HEX_CHARS[v >>> 4];
            hex[i * 2 + 1] = HEX_CHARS[v & 0x0F];
        }
        return new String(hex);
    }

    void close() {
        closed = true;
        listener = null;
        feedbackSync.close();
        worker.shutdownNow();
        publicWorker.shutdownNow();
        images.shutdownNow();
        downloads.shutdownNow();
        bitmaps.evictAll();
    }
}
