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
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.function.LongSupplier;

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
    private static final int MAX_CACHE_BYTES = 2_000_000;

    static final class Feed {
        final String cacheName;
        List<CatalogItem> movies = new ArrayList<>(), shows = new ArrayList<>();
        final CatalogRanking movieRanking = new CatalogRanking(), showRanking = new CatalogRanking();
        final CatalogRefresh refresh = new CatalogRefresh();
        long syncedAt, lastAttempt;
        boolean loading;
        int error;
        Feed(String cacheName) { this.cacheName = cacheName; }
    }

    interface Listener { void changed(int source); }

    private final Context appContext;
    private final NuvioSession.FileStore store;
    private final LongSupplier elapsedClock;
    private volatile File filesDir, cacheDir, posterDir;
    private final RecommendationFeedback feedback;
    private final FeedbackSync feedbackSync;
    private JSONArray completed = new JSONArray(), reviewed, positives;
    private JSONArray observed = new JSONArray();
    private JSONArray observedPositives = new JSONArray();
    private final Set<String> observedMovies = new HashSet<>();
    private Set<String> completedShows = Collections.emptySet();
    private volatile boolean enhanced;
    private final android.content.SharedPreferences preferences;
    private volatile TmdbCatalog tmdb = new TmdbCatalog("", null);
    private final ContentResolver resolver;
    private final Feed[] feeds = new Feed[CatalogSource.COUNT];
    private final Boolean[] pendingRefreshes = new Boolean[CatalogSource.COUNT];
    private final Executor main;
    private final ExecutorService worker;
    private final ExecutorService publicWorker;
    private final ThreadPoolExecutor images;
    private final ThreadPoolExecutor downloads;
    private volatile int posterGeneration;
    private volatile int posterWidth = 300, posterHeight = 450;
    private long posterBytes = -1;
    private RecommendationTaste rankedTaste;
    private final LruCache<String, Bitmap> bitmaps;
    private final Set<String> watchedMovies = new HashSet<>(), watchedShows = new HashSet<>();
    private List<String> nuvioAddonBases = Collections.emptyList();
    private String fingerprint = "";
    private volatile boolean closed;
    private boolean hydrated, nuvioCacheLoading;
    private int accountGeneration, observeGeneration;
    private Listener listener;
    private Runnable hydrationListener;

    void posterTarget(int widthPx, int heightPx) { posterWidth = widthPx; posterHeight = heightPx; }
    void trimMemory() { if (bitmaps != null) bitmaps.evictAll(); }

    RecommendationRepository(Context context) {
        this.appContext = context.getApplicationContext();
        this.store = NuvioSession.ATOMIC_STORE;
        this.elapsedClock = android.os.SystemClock::elapsedRealtime;
        this.resolver = appContext.getContentResolver();
        this.preferences = appContext.getSharedPreferences("discovery", 0);
        this.main = new Handler(Looper.getMainLooper())::post;
        this.worker = Executors.newSingleThreadExecutor();
        this.publicWorker = Executors.newSingleThreadExecutor();
        this.images = (ThreadPoolExecutor) Executors.newFixedThreadPool(4);
        this.downloads = (ThreadPoolExecutor) Executors.newFixedThreadPool(4);
        this.bitmaps = new LruCache<String, Bitmap>(
                PosterSampling.cacheBytes(Runtime.getRuntime().maxMemory())) {
            @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getByteCount(); }
        };
        initFeeds();
        this.feedback = new RecommendationFeedback(() -> new File(filesDir(), "recommendation-feedback.json"),
                fingerprint, store, true);
        this.feedbackSync = new FeedbackSync(appContext, message -> {
            if (message == R.string.reco_sync_done && !closed) publish(NUVIO_CATALOGS);
        });
        hydrate();
    }

    RecommendationRepository(File filesDir, File cacheDir, NuvioSession.FileStore store,
                             ExecutorService worker, ExecutorService publicWorker, Executor main,
                             FeedbackSync feedbackSync, LongSupplier elapsedClock) {
        this.appContext = null;
        this.filesDir = filesDir;
        this.cacheDir = cacheDir;
        this.store = store == null ? NuvioSession.ATOMIC_STORE : store;
        this.elapsedClock = elapsedClock;
        this.resolver = null;
        this.preferences = null;
        this.main = main;
        this.worker = worker;
        this.publicWorker = publicWorker;
        this.images = null;
        this.downloads = null;
        this.bitmaps = null;
        initFeeds();
        this.feedback = new RecommendationFeedback(() -> new File(filesDir(), "recommendation-feedback.json"),
                fingerprint, this.store, true);
        this.feedbackSync = feedbackSync;
        hydrate();
    }

    private void initFeeds() {
        feeds[NUVIO_CATALOGS] = new Feed("nuvio-catalogs-cache.json");
        feeds[LIBRARY] = new Feed("nuvio-library-cache.json");
        feeds[TRENDING] = new Feed("trending-cache.json");
        feeds[RECENT] = new Feed("recent-cache.json");
    }

    private File filesDir() {
        File dir = filesDir;
        if (dir == null) {
            dir = appContext.getFilesDir();
            filesDir = dir;
        }
        return dir;
    }

    private File cacheDir() {
        File dir = cacheDir;
        if (dir == null) {
            dir = appContext.getCacheDir();
            cacheDir = dir;
        }
        return dir;
    }

    private File posterDir() {
        File dir = posterDir;
        if (dir == null) {
            dir = new File(cacheDir(), "posters");
            posterDir = dir;
        }
        return dir;
    }

    private File cacheFile(Feed feed) {
        return new File(filesDir(), feed.cacheName);
    }

    private void hydrate() {
        if (closed) return;
        worker.execute(() -> {
            if (closed) return;
            File files = filesDir();
            File cache = cacheDir();
            File posters = posterDir();
            if (!posters.isDirectory()) posters.mkdirs();

            Set<String> loadedWatchedMovies = new HashSet<>();
            Set<String> loadedWatchedShows = new HashSet<>();
            JSONObject options = new JSONObject();
            try {
                options = readJson(new File(files, "recommendations-config.json"));
                addIds(loadedWatchedMovies, options.optJSONArray("watched_movie_ids"));
                addIds(loadedWatchedShows, options.optJSONArray("watched_series_ids"));
            } catch (Exception ignored) { }
            JSONObject profile = options.optJSONObject("taste_profile");
            JSONArray loadedCompleted = profile != null && profile.optInt("schema") == 1 && profile.optJSONArray("completed") != null
                    ? profile.optJSONArray("completed") : new JSONArray();
            JSONArray loadedReviewed = profile != null && profile.optInt("schema") == 1 ? profile.optJSONArray("viewing") : null;
            JSONArray loadedPositives = profile != null && profile.optInt("schema") == 1 ? profile.optJSONArray("positives") : null;
            JSONObject tuning = options.optJSONObject("recommendation_options");
            boolean loadedEnhanced = tuning != null && tuning.optBoolean("enhanced", false);
            TmdbCatalog loadedTmdb = new TmdbCatalog(options.optString("tmdb_read_token"), new File(cache, "tmdb"));

            feedback.load();

            List<CatalogItem> trendingMovies = null, trendingShows = null;
            long trendingSyncedAt = 0;
            try {
                JSONObject cached = readJson(cacheFile(feeds[TRENDING]));
                if (CatalogItem.cacheMatches(cached, accountFor(TRENDING, loadedEnhanced, ""), TRENDING)) {
                    trendingMovies = CatalogItem.parse(cached.getJSONArray("movies"), "movie", false, loadedWatchedMovies);
                    trendingShows = CatalogItem.parse(cached.getJSONArray("shows"), "series", false, loadedWatchedShows);
                    trendingSyncedAt = cached.optLong("synced_at");
                }
            } catch (Exception ignored) { }

            List<CatalogItem> recentMovies = null, recentShows = null;
            long recentSyncedAt = 0;
            try {
                JSONObject cached = readJson(cacheFile(feeds[RECENT]));
                if (CatalogItem.cacheMatches(cached, accountFor(RECENT, loadedEnhanced, ""), RECENT)) {
                    recentMovies = CatalogItem.parse(cached.getJSONArray("movies"), "movie", false, loadedWatchedMovies);
                    recentShows = CatalogItem.parse(cached.getJSONArray("shows"), "series", false, loadedWatchedShows);
                    recentSyncedAt = cached.optLong("synced_at");
                }
            } catch (Exception ignored) { }

            final List<CatalogItem> finalTrendingMovies = trendingMovies, finalTrendingShows = trendingShows;
            final long finalTrendingSyncedAt = trendingSyncedAt;
            final List<CatalogItem> finalRecentMovies = recentMovies, finalRecentShows = recentShows;
            final long finalRecentSyncedAt = recentSyncedAt;
            main.execute(() -> {
                if (closed) return;
                watchedMovies.clear();
                watchedMovies.addAll(loadedWatchedMovies);
                watchedShows.clear();
                watchedShows.addAll(loadedWatchedShows);
                completed = loadedCompleted;
                reviewed = loadedReviewed;
                positives = loadedPositives;
                enhanced = loadedEnhanced;
                tmdb = loadedTmdb;
                if (finalTrendingMovies != null && feeds[TRENDING].syncedAt == 0) {
                    feeds[TRENDING].movies = finalTrendingMovies;
                    feeds[TRENDING].shows = finalTrendingShows;
                    feeds[TRENDING].syncedAt = finalTrendingSyncedAt;
                }
                if (finalRecentMovies != null && feeds[RECENT].syncedAt == 0) {
                    feeds[RECENT].movies = finalRecentMovies;
                    feeds[RECENT].shows = finalRecentShows;
                    feeds[RECENT].syncedAt = finalRecentSyncedAt;
                }
                rankedTaste = null;
                hydrated = true;
                if (hydrationListener != null) hydrationListener.run();
                publish(TRENDING);
                publish(RECENT);
                publish(NUVIO_CATALOGS);
                drainPendingRefreshes();
            });
        });
    }

    private void drainPendingRefreshes() {
        for (int source : new int[]{TRENDING, RECENT, NUVIO_CATALOGS}) {
            Boolean force = pendingRefreshes[source];
            if (force == null) continue;
            if (source == NUVIO_CATALOGS && nuvioCacheLoading) continue;
            pendingRefreshes[source] = null;
            refresh(source, force);
        }
    }

    void onHydrated(Runnable listener) {
        this.hydrationListener = listener;
        if (listener != null && hydrated && !closed) listener.run();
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
            int expected = ++accountGeneration;
            feed.movies = new ArrayList<>();
            feed.shows = new ArrayList<>();
            feed.syncedAt = 0;
            feed.error = 0;
            feed.refresh.reset();
            rankedTaste = null;
            if (!nextFp.isEmpty() && !closed) {
                nuvioCacheLoading = true;
                String expectedAccount = account(NUVIO_CATALOGS);
                worker.execute(() -> {
                    if (closed || accountGeneration != expected) return;
                    List<CatalogItem> loadedMovies = null, loadedShows = null;
                    long loadedSyncedAt = 0;
                    try {
                        JSONObject cache = readJson(cacheFile(feed));
                        if (CatalogItem.cacheMatches(cache, expectedAccount, NUVIO_CATALOGS)) {
                            loadedMovies = CatalogItem.parse(cache.getJSONArray("movies"), "movie", false, Collections.emptySet());
                            loadedShows = CatalogItem.parse(cache.getJSONArray("shows"), "series", false, Collections.emptySet());
                            loadedSyncedAt = cache.optLong("synced_at");
                        }
                    } catch (Exception ignored) { }
                    final List<CatalogItem> finalMovies = loadedMovies, finalShows = loadedShows;
                    final long finalSyncedAt = loadedSyncedAt;
                    main.execute(() -> {
                        if (closed || accountGeneration != expected) return;
                        nuvioCacheLoading = false;
                        if (finalMovies != null && feed.syncedAt == 0) {
                            feed.movies = finalMovies;
                            feed.shows = finalShows;
                            feed.syncedAt = finalSyncedAt;
                        }
                        rankedTaste = null;
                        publish(NUVIO_CATALOGS);
                        if (hydrated) drainPendingRefreshes();
                    });
                });
            } else {
                nuvioCacheLoading = false;
                pendingRefreshes[NUVIO_CATALOGS] = null;
            }
            publish(NUVIO_CATALOGS);
        }
        if ((accountChanged || listChanged) && !next.isEmpty()) {
            refresh(NUVIO_CATALOGS, true);
        }
    }

    boolean configured() { return !fingerprint.isEmpty() && !nuvioAddonBases.isEmpty(); }
    boolean hasNuvioAddons() { return !nuvioAddonBases.isEmpty(); }
    boolean enhanced() { return enhanced; }
    boolean recentOnly() { return !enhanced || preferences == null || preferences.getBoolean("recent_only", true); }
    void togglePeriod() { if (preferences != null) preferences.edit().putBoolean("recent_only", !recentOnly()).apply(); }

    void observe(JSONObject values) {
        if (closed) return;
        int expected = ++observeGeneration;
        JSONArray nextObserved = values != null && values.optJSONArray("series") != null ? values.optJSONArray("series") : new JSONArray();
        JSONArray nextPositives = values != null && values.optJSONArray("movies") != null ? values.optJSONArray("movies") : new JSONArray();
        if (nextObserved.length() == 0 && nextPositives.length() == 0) {
            observed = nextObserved;
            observedPositives = nextPositives;
            observedMovies.clear();
            completedShows = Collections.emptySet();
            rankedTaste = null;
            publish(NUVIO_CATALOGS);
            publish(RECENT);
            publish(TRENDING);
            return;
        }
        worker.execute(() -> {
            if (closed || observeGeneration != expected) return;
            Set<String> nextMovies = NuvioViewing.movieIds(values);
            Set<String> nextCompleted = completedShowIds(nextObserved);
            main.execute(() -> {
                if (closed || observeGeneration != expected) return;
                observed = nextObserved;
                observedPositives = nextPositives;
                observedMovies.clear();
                observedMovies.addAll(nextMovies);
                completedShows = nextCompleted;
                rankedTaste = null;
                publish(NUVIO_CATALOGS);
                publish(RECENT);
                publish(TRENDING);
            });
        });
    }

    Feed feed(int source) {
        Feed stored = feeds[source];
        Feed feed = new Feed(stored == null ? "" : stored.cacheName);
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

    private static Set<String> completedShowIds(JSONArray series) {
        Set<String> done = new HashSet<>();
        for (int i = 0; i < series.length(); i++) {
            JSONObject record = series.optJSONObject(i);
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
        boolean saved = feedback.chooseInMemory(item, decision, seasons);
        if (saved) {
            rankedTaste = null;
            if (!closed) worker.execute(feedback::persist);
            if (feedbackSync != null) {
                try {
                    feedbackSync.choice(new JSONObject()
                            .put("id", item.id)
                            .put("type", item.type)
                            .put("name", item.name)
                            .put("decision", decision)
                            .put("seasons", seasons));
                } catch (Exception ignored) { }
            }
        }
        return saved;
    }

    boolean feedbackSyncEnabled() { return feedbackSync != null && feedbackSync.enabled(); }
    int feedbackSyncMessage() { return feedbackSync == null ? R.string.reco_sync_off : feedbackSync.statusMessage(); }
    void toggleFeedbackSync() {
        if (feedbackSync == null) return;
        if (feedbackSync.enabled()) feedbackSync.disable();
        else feedbackSync.enable(feedback.entries());
    }
    void retryFeedbackSync() { if (feedbackSync != null) feedbackSync.retry(); }
    boolean resetFeedback() {
        boolean saved = feedback.resetInMemory();
        if (saved) {
            rankedTaste = null;
            if (!closed) worker.execute(feedback::persist);
            if (feedbackSync != null) feedbackSync.cancelPending();
        }
        return saved;
    }

    static boolean hasTmdb(Feed feed) {
        for (CatalogItem item : feed.movies) if ("TMDb".equals(item.provider)) return true;
        for (CatalogItem item : feed.shows) if ("TMDb".equals(item.provider)) return true;
        return false;
    }

    String account(int source) {
        return accountFor(source, enhanced, fingerprint);
    }

    private static String accountFor(int source, boolean enhancedMode, String fp) {
        if (source == RECENT) return (enhancedMode ? "cinemeta-discovery-v2-" : "cinemeta-recent-v3-") + java.time.LocalDate.now().getYear();
        if (source == TRENDING) return POPULAR_ACCOUNT;
        return "nuvio-" + fp;
    }

    void listen(Listener listener) { this.listener = listener; }
    private void publish(int source) { if (!closed && listener != null) listener.changed(source); }

    void refresh(int source, boolean force) {
        if (!CatalogSource.networkFeed(source) || closed) return;
        if (!hydrated || (source == NUVIO_CATALOGS && nuvioCacheLoading)) {
            pendingRefreshes[source] = Boolean.TRUE.equals(pendingRefreshes[source]) || force;
            return;
        }
        Feed feed = feeds[source];
        long now = System.currentTimeMillis();
        if ((!CatalogSource.publicFeed(source) && !configured()) || feed.loading) return;
        if (!feed.refresh.due(force, now, elapsedClock.getAsLong(), feed.syncedAt)) return;
        feed.loading = true;
        feed.lastAttempt = now;
        feed.error = 0;
        publish(source);
        List<CatalogItem> previousMovies = new ArrayList<>(feed.movies);
        List<CatalogItem> previousShows = new ArrayList<>(feed.shows);
        List<String> addonsSnapshot = new ArrayList<>(nuvioAddonBases);
        String refreshAccount = account(source);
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
                        .put("account", refreshAccount)
                        .put("source", source)
                        .put("synced_at", at)
                        .put("movies", CatalogItem.json(movies))
                        .put("shows", CatalogItem.json(shows));
                writeAtomic(cacheFile(feed), cache.toString().getBytes(StandardCharsets.UTF_8));
                main.execute(() -> {
                    if (closed) return;
                    rankedTaste = null;
                    feed.movies = movies;
                    feed.shows = shows;
                    feed.syncedAt = at;
                    feed.refresh.succeeded(elapsedClock.getAsLong());
                    feed.error = 0;
                    feed.loading = false;
                    publish(source);
                });
            } catch (Exception failure) {
                final int status = failure instanceof StatusException ? ((StatusException) failure).status : -1;
                main.execute(() -> {
                    if (!closed) {
                        feed.refresh.failed(elapsedClock.getAsLong(), status);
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

    private JSONObject readJson(File file) throws Exception {
        if (!store.exists(file) || store.length(file) > MAX_CACHE_BYTES) throw new Exception();
        return new JSONObject(new String(store.read(file, MAX_CACHE_BYTES), StandardCharsets.UTF_8));
    }

    private void writeAtomic(File file, byte[] bytes) throws Exception {
        store.write(file, bytes, MAX_CACHE_BYTES);
    }

    private static final class StatusException extends Exception {
        final int status;
        StatusException(int status) { this.status = status; }
    }

    private static byte[] download(String address, int maxBytes, int redirectPolicy) throws Exception {
        for (int redirects = 0; redirects <= 2; redirects++) {
            URI uri = URI.create(address);
            if (!"https".equals(uri.getScheme()) || uri.getHost() == null || uri.getUserInfo() != null) throw new Exception();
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
        artwork(address, view, posterWidth, posterHeight);
    }

    void artwork(String address, ImageView view, int width, int height) {
        artwork(address, view, width, height, false, 1f);
    }

    void artwork(String address, ImageView view, int width, int height, boolean fade, float targetAlpha) {
        if (closed) return;
        PosterRequest previous = view.getTag() instanceof PosterRequest ? (PosterRequest) view.getTag() : null;
        if (!address.isEmpty() && previous != null
                && previous.reusable(address, posterGeneration, view.getDrawable() != null)) return;
        PosterRequest request = new PosterRequest(address, posterGeneration);
        view.setTag(request);
        if (address.isEmpty()) { view.setImageDrawable(null); return; }
        Bitmap ready = bitmaps.get(address);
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
        images.execute(() -> loadPoster(request, view, false, width, height, fade, targetAlpha));
    }

    private void loadPoster(PosterRequest request, ImageView view, boolean network, int width, int height, boolean fade, float targetAlpha) {
        String address = request.address;
        int generation = request.generation;
        try {
            if (closed || generation != posterGeneration) return;
            File file = new File(posterDir(), hash(address));
            byte[] data = null;
            if (!network) {
                if (file.isFile()) try (InputStream input = new java.io.FileInputStream(file)) {
                    data = PosterData.read(input);
                } catch (Exception invalidCache) { discardPoster(file); }
            } else {
                if (address.startsWith("content://")) {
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
                    downloads.execute(() -> loadPoster(request, view, true, width, height, fade, targetAlpha));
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
            main.execute(() -> {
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
        File dir = posterDir();
        synchronized (dir) {
            long size = file.length();
            if (file.delete() && posterBytes >= 0) posterBytes -= size;
        }
    }

    private void savePoster(File file, byte[] data) throws Exception {
        File dir = posterDir();
        synchronized (dir) {
            if (!dir.isDirectory()) dir.mkdirs();
            if (posterBytes < 0) {
                posterBytes = 0;
                File[] initial = dir.listFiles();
                if (initial != null) for (File f : initial) posterBytes += f.length();
            }
            long previous = file.isFile() ? file.length() : 0;
            writeAtomic(file, data);
            posterBytes += data.length - previous;
            if (posterBytes > 12_000_000) {
                File[] files = dir.listFiles();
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
        hydrationListener = null;
        if (feedbackSync != null) feedbackSync.close();
        worker.shutdownNow();
        publicWorker.shutdownNow();
        if (images != null) images.shutdownNow();
        if (downloads != null) downloads.shutdownNow();
        if (bitmaps != null) bitmaps.evictAll();
    }
}
