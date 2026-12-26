package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * Pure-Java coordinator for Nuvio account sync:
 * Stage 1: concurrent Supabase fetches (watchProgress, watchedItems, library, syncOwner+addons) on a 4-thread pool.
 * Stage 2: immediate publication of Library, Addons, and movie viewing exclusions.
 * Stage 3: concurrent Cinemeta metadata fetches on the 4-thread pool, followed by Continue Watching/Upcoming publication.
 */
final class NuvioSyncCoordinator {
    static final int PROFILE_ID = 1;
    static final int POOL_SIZE = 4;
    static final long META_TTL_MS = 6 * 3_600_000L;
    static final int META_CACHE_MAX = 48;

    interface Api {
        JSONObject refreshToken(String refreshToken) throws Exception;
        String syncOwner(String accessToken) throws Exception;
        JSONArray watchProgress(String accessToken, int profileId) throws Exception;
        JSONArray watchedItems(String accessToken, int profileId) throws Exception;
        JSONArray library(String accessToken, int profileId) throws Exception;
        JSONArray addons(String accessToken, String ownerId, int profileId) throws Exception;
        JSONObject meta(String type, String id) throws Exception;
    }

    interface Clock {
        long nowMs();
        LocalDate today();
    }

    static final Api LIVE_API = new Api() {
        @Override public JSONObject refreshToken(String refreshToken) throws Exception {
            return NuvioApi.refreshToken(refreshToken);
        }
        @Override public String syncOwner(String accessToken) throws Exception {
            return NuvioApi.syncOwner(accessToken);
        }
        @Override public JSONArray watchProgress(String accessToken, int profileId) throws Exception {
            return NuvioApi.watchProgress(accessToken, profileId);
        }
        @Override public JSONArray watchedItems(String accessToken, int profileId) throws Exception {
            return NuvioApi.watchedItems(accessToken, profileId);
        }
        @Override public JSONArray library(String accessToken, int profileId) throws Exception {
            return NuvioApi.library(accessToken, profileId);
        }
        @Override public JSONArray addons(String accessToken, String ownerId, int profileId) throws Exception {
            return NuvioApi.addons(accessToken, ownerId, profileId);
        }
        @Override public JSONObject meta(String type, String id) throws Exception {
            return NuvioApi.meta(type, id);
        }
    };

    static final Clock SYSTEM_CLOCK = new Clock() {
        @Override public long nowMs() { return System.currentTimeMillis(); }
        @Override public LocalDate today() { return LocalDate.now(); }
    };

    static final class Stage2Result {
        final NuvioSession.Token token;
        final List<CatalogItem> libraryMovies;
        final List<CatalogItem> libraryShows;
        final List<String> addonBases;
        final boolean addonsChanged;
        final JSONObject movieViewing;
        final boolean moviesChanged;
        final JSONObject libraryJson;
        final JSONObject addonsJson;
        final long syncedAt;

        Stage2Result(NuvioSession.Token token, List<CatalogItem> libraryMovies, List<CatalogItem> libraryShows,
                List<String> addonBases, boolean addonsChanged, JSONObject movieViewing, boolean moviesChanged,
                JSONObject libraryJson, JSONObject addonsJson, long syncedAt) {
            this.token = token;
            this.libraryMovies = libraryMovies;
            this.libraryShows = libraryShows;
            this.addonBases = addonBases;
            this.addonsChanged = addonsChanged;
            this.movieViewing = movieViewing;
            this.moviesChanged = moviesChanged;
            this.libraryJson = libraryJson;
            this.addonsJson = addonsJson;
            this.syncedAt = syncedAt;
        }
    }

    static final class Stage3Result {
        final NuvioSession.Token token;
        final List<NuvioProgress.Item> watching;
        final List<NuvioProgress.Item> upcoming;
        final JSONObject nextViewing;
        final boolean seriesChanged;
        final JSONObject resumeJson;
        final long syncedAt;

        Stage3Result(NuvioSession.Token token, List<NuvioProgress.Item> watching, List<NuvioProgress.Item> upcoming,
                JSONObject nextViewing, boolean seriesChanged, JSONObject resumeJson, long syncedAt) {
            this.token = token;
            this.watching = watching;
            this.upcoming = upcoming;
            this.nextViewing = nextViewing;
            this.seriesChanged = seriesChanged;
            this.resumeJson = resumeJson;
            this.syncedAt = syncedAt;
        }
    }

    interface Sink {
        void persistToken(int expected, NuvioSession.Token next);
        void onStage2(int expected, Stage2Result result);
        void onStage3(int expected, Stage3Result result);
        void onFailure(int expected, Exception failure);
    }

    private interface ApiCall<T> { T run(NuvioSession.Token token) throws Exception; }

    private final Api api;
    private final Clock clock;
    private final ExecutorService orchestrator = Executors.newSingleThreadExecutor();
    private final ThreadPoolExecutor pool = (ThreadPoolExecutor) Executors.newFixedThreadPool(POOL_SIZE);

    private final Object futuresLock = new Object();
    private final Object refreshLock = new Object();
    private final Object syncOwnerLock = new Object();
    private final Object metaLock = new Object();

    private final List<Future<?>> activeFutures = new ArrayList<>();
    private final Map<String, JSONObject> metaCache = new LinkedHashMap<>();
    private final Map<String, Long> metaFetchedAt = new LinkedHashMap<>();

    private Future<?> parentTask;
    private volatile boolean closed;
    private volatile int generation;
    private volatile NuvioSession.Token activeToken;
    private String cachedSyncOwnerFp = "";
    private String cachedSyncOwner = "";

    NuvioSyncCoordinator() {
        this(LIVE_API, SYSTEM_CLOCK);
    }

    NuvioSyncCoordinator(Api api, Clock clock) {
        this.api = api;
        this.clock = clock;
    }

    int generation() { return generation; }

    boolean isClosed() { return closed; }

    boolean isStale(int expected) { return closed || generation != expected; }

    void setToken(NuvioSession.Token token, String fingerprint) {
        activeToken = token;
        synchronized (syncOwnerLock) {
            if (fingerprint == null || fingerprint.isEmpty() || !fingerprint.equals(cachedSyncOwnerFp)) {
                cachedSyncOwnerFp = "";
                cachedSyncOwner = "";
            }
        }
    }

    void clearSyncOwner() {
        synchronized (syncOwnerLock) {
            cachedSyncOwnerFp = "";
            cachedSyncOwner = "";
        }
    }

    void resetAccount(NuvioSession.Token nextToken) {
        synchronized (futuresLock) {
            cancelCurrentLocked();
        }
        activeToken = nextToken;
        clearSyncOwner();
    }

    void cancelAndClearAccount() {
        synchronized (futuresLock) {
            cancelCurrentLocked();
        }
        activeToken = null;
        clearSyncOwner();
    }

    void close() {
        closed = true;
        synchronized (futuresLock) {
            cancelCurrentLocked();
        }
        activeToken = null;
        clearSyncOwner();
        orchestrator.shutdownNow();
        pool.shutdownNow();
    }

    int metaCacheSize() {
        synchronized (metaLock) {
            return metaCache.size();
        }
    }

    Future<?> startSync(NuvioSession.Token initialToken, String fingerprint, JSONObject previousViewing,
            List<String> previousAddons, Sink sink) {
        final int expected;
        final List<String> baselineAddons = previousAddons == null
                ? Collections.emptyList() : new ArrayList<>(previousAddons);
        final String fp = fingerprint == null ? "" : fingerprint;
        final long now = clock.nowMs();
        final LocalDate today = clock.today();

        synchronized (futuresLock) {
            if (closed) return null;
            expected = generation;
            activeToken = initialToken;
            parentTask = orchestrator.submit(() -> runSync(expected, initialToken, fp, previousViewing,
                    baselineAddons, now, today, sink));
            return parentTask;
        }
    }

    private void runSync(int expected, NuvioSession.Token currentToken, String fingerprint,
            JSONObject previousViewing, List<String> previousAddons, long now, LocalDate today, Sink sink) {
        List<Future<?>> runFutures = new ArrayList<>();
        try {
            if (isStale(expected)) return;
            NuvioSession.Token active = ensureFreshToken(expected, currentToken, sink);
            if (isStale(expected)) return;

            // Stage 1: Four independent Supabase request groups in parallel.
            Future<JSONArray> progressFuture = submitChild(expected, runFutures,
                    () -> callWithRefresh(expected, active, sink, t -> api.watchProgress(t.accessToken, PROFILE_ID)));
            Future<JSONArray> watchedFuture = submitChild(expected, runFutures,
                    () -> callWithRefresh(expected, active, sink, t -> api.watchedItems(t.accessToken, PROFILE_ID)));
            Future<JSONArray> libraryFuture = submitChild(expected, runFutures,
                    () -> callWithRefresh(expected, active, sink, t -> api.library(t.accessToken, PROFILE_ID)));
            Future<List<String>> addonsFuture = submitChild(expected, runFutures, () -> {
                try {
                    String owner = cachedSyncOwner(fingerprint);
                    if (owner == null) {
                        owner = callWithRefresh(expected, active, sink, t -> api.syncOwner(t.accessToken));
                        cacheSyncOwner(expected, fingerprint, owner);
                    }
                    String resolvedOwner = owner;
                    JSONArray addonRows = callWithRefresh(expected, active, sink,
                            t -> api.addons(t.accessToken, resolvedOwner, PROFILE_ID));
                    return NuvioAddons.fromSupabase(addonRows);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw interrupted;
                } catch (Exception ignored) {
                    /* Addon list failure must not discard Continue/Library sync. */
                    return previousAddons;
                }
            });

            JSONArray progressRows;
            JSONArray watchedRows;
            JSONArray libraryRows;
            List<String> nextAddons;
            try {
                progressRows = awaitRequired(progressFuture);
                watchedRows = awaitRequired(watchedFuture);
                libraryRows = awaitRequired(libraryFuture);
                nextAddons = awaitAddons(addonsFuture, previousAddons);
            } catch (Exception failure) {
                cancelRunFutures(runFutures);
                throw failure;
            }
            if (isStale(expected) || Thread.currentThread().isInterrupted()) return;

            // Stage 2: Publish ready Library, Addons, and movie viewing exclusions before Cinemeta lookups.
            Map<String, JSONObject> libMap = NuvioProgress.libraryMap(libraryRows);
            List<CatalogItem> nextLibMovies = NuvioProgress.libraryItems(libraryRows, "movie");
            List<CatalogItem> nextLibShows = NuvioProgress.libraryItems(libraryRows, "series");
            NuvioProgress.SyncIndex syncIndex = NuvioProgress.index(progressRows, watchedRows, now);
            JSONObject movieViewing = NuvioViewing.update(previousViewing, syncIndex,
                    Collections.emptyMap(), today);
            boolean moviesChanged = !NuvioViewing.sameEvidence(previousViewing, movieViewing);
            boolean addonsChanged = !nextAddons.equals(previousAddons);

            JSONObject libJson = new JSONObject()
                    .put("movies", CatalogItem.json(nextLibMovies))
                    .put("shows", CatalogItem.json(nextLibShows))
                    .put("synced_at", now);
            JSONObject addonsJson = new JSONObject()
                    .put("bases", new JSONArray(nextAddons))
                    .put("synced_at", now);

            if (isStale(expected) || Thread.currentThread().isInterrupted()) return;
            NuvioSession.Token stage2Token = latestToken(active);
            sink.onStage2(expected, new Stage2Result(stage2Token, nextLibMovies, nextLibShows, nextAddons,
                    addonsChanged, movieViewing, moviesChanged, libJson, addonsJson, now));

            // Stage 3: Concurrent Cinemeta metadata lookups for cache-missed or expired titles.
            List<NuvioProgress.Lookup> lookups = NuvioProgress.lookups(syncIndex, libMap);
            Map<String, JSONObject> meta = fetchMetadata(expected, runFutures, lookups, now);
            if (meta == null || isStale(expected) || Thread.currentThread().isInterrupted()) return;

            List<NuvioProgress.Item> nextWatching = NuvioProgress.build(syncIndex, libMap, meta, false, now);
            List<NuvioProgress.Item> nextUpcoming = NuvioProgress.build(syncIndex, libMap, meta, true, now);
            JSONObject nextViewing = NuvioViewing.updateSeries(movieViewing, syncIndex, meta, today);
            boolean seriesChanged = !NuvioViewing.sameEvidence(movieViewing, nextViewing);

            JSONObject resumeJson = new JSONObject()
                    .put("watching", NuvioProgress.json(nextWatching))
                    .put("upcoming", NuvioProgress.json(nextUpcoming))
                    .put("synced_at", now);

            if (isStale(expected) || Thread.currentThread().isInterrupted()) return;
            NuvioSession.Token finalToken = latestToken(stage2Token);
            sink.onStage3(expected, new Stage3Result(finalToken, nextWatching, nextUpcoming,
                    nextViewing, seriesChanged, resumeJson, now));
        } catch (InterruptedException | CancellationException cancelled) {
            cancelRunFutures(runFutures);
        } catch (Exception failure) {
            cancelRunFutures(runFutures);
            if (!isStale(expected)) {
                sink.onFailure(expected, failure);
            }
        } finally {
            synchronized (futuresLock) {
                activeFutures.removeAll(runFutures);
            }
        }
    }

    private Map<String, JSONObject> fetchMetadata(int expected, List<Future<?>> runFutures,
            List<NuvioProgress.Lookup> lookups, long now) {
        Map<String, JSONObject> meta = new LinkedHashMap<>();
        List<NuvioProgress.Lookup> toFetch = new ArrayList<>();

        synchronized (metaLock) {
            for (NuvioProgress.Lookup lookup : lookups) {
                String key = lookup.key();
                Long fetched = metaFetchedAt.get(key);
                if (metaCache.containsKey(key) && fetched != null && now - fetched < META_TTL_MS) {
                    meta.put(key, metaCache.get(key));
                } else {
                    toFetch.add(lookup);
                }
            }
        }

        List<Future<JSONObject>> metaFutures = new ArrayList<>(toFetch.size());
        for (NuvioProgress.Lookup lookup : toFetch) {
            if (isStale(expected) || Thread.currentThread().isInterrupted()) return null;
            metaFutures.add(submitChild(expected, runFutures, () -> api.meta(lookup.type, lookup.id)));
        }

        for (int i = 0; i < toFetch.size(); i++) {
            if (isStale(expected) || Thread.currentThread().isInterrupted()) return null;
            String key = toFetch.get(i).key();
            try {
                JSONObject fetchedMeta = metaFutures.get(i).get();
                synchronized (metaLock) {
                    if (fetchedMeta != null) {
                        metaCache.put(key, fetchedMeta);
                        metaFetchedAt.put(key, now);
                        while (metaCache.size() > META_CACHE_MAX) {
                            String first = metaCache.keySet().iterator().next();
                            metaCache.remove(first);
                            metaFetchedAt.remove(first);
                        }
                    }
                    if (metaCache.containsKey(key)) meta.put(key, metaCache.get(key));
                }
            } catch (InterruptedException | CancellationException cancelled) {
                return null;
            } catch (ExecutionException failure) {
                if (failure.getCause() instanceof InterruptedException) return null;
                synchronized (metaLock) {
                    if (metaCache.containsKey(key)) meta.put(key, metaCache.get(key));
                }
            }
        }
        return meta;
    }

    private <T> Future<T> submitChild(int expected, List<Future<?>> runFutures, Callable<T> task) {
        synchronized (futuresLock) {
            if (isStale(expected)) throw new CancellationException("Stale sync generation");
            Future<T> future = pool.submit(task);
            activeFutures.add(future);
            runFutures.add(future);
            return future;
        }
    }

    private void cancelCurrentLocked() {
        generation++;
        if (parentTask != null) {
            parentTask.cancel(true);
            parentTask = null;
        }
        for (Future<?> future : activeFutures) {
            future.cancel(true);
        }
        activeFutures.clear();
    }

    private void cancelRunFutures(List<Future<?>> runFutures) {
        for (Future<?> future : runFutures) {
            future.cancel(true);
        }
    }

    private static <T> T awaitRequired(Future<T> future) throws Exception {
        try {
            return future.get();
        } catch (ExecutionException failure) {
            Throwable cause = failure.getCause();
            if (cause instanceof Exception) throw (Exception) cause;
            if (cause instanceof Error) throw (Error) cause;
            throw new Exception(cause);
        }
    }

    private static List<String> awaitAddons(Future<List<String>> future, List<String> fallback)
            throws InterruptedException {
        try {
            List<String> result = future.get();
            return result != null ? result : fallback;
        } catch (CancellationException cancelled) {
            throw cancelled;
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof InterruptedException) {
                throw (InterruptedException) failure.getCause();
            }
            return fallback;
        }
    }

    private String cachedSyncOwner(String fingerprint) {
        if (fingerprint == null || fingerprint.isEmpty()) return null;
        synchronized (syncOwnerLock) {
            if (fingerprint.equals(cachedSyncOwnerFp) && cachedSyncOwner != null && !cachedSyncOwner.isEmpty()) {
                return cachedSyncOwner;
            }
            return null;
        }
    }

    private void cacheSyncOwner(int expected, String fingerprint, String owner) {
        if (fingerprint == null || fingerprint.isEmpty() || owner == null || owner.isEmpty()) return;
        synchronized (syncOwnerLock) {
            if (isStale(expected)) return;
            cachedSyncOwnerFp = fingerprint;
            cachedSyncOwner = owner;
        }
    }

    private NuvioSession.Token latestToken(NuvioSession.Token fallback) {
        NuvioSession.Token current = activeToken;
        return current != null && current.valid() ? current : fallback;
    }

    private NuvioSession.Token ensureFreshToken(int expected, NuvioSession.Token current, Sink sink) throws Exception {
        if (!current.expiredSoon(clock.nowMs())) return current;
        synchronized (refreshLock) {
            if (isStale(expected) || Thread.currentThread().isInterrupted()) throw new InterruptedException();
            NuvioSession.Token latest = latestToken(current);
            if (!latest.expiredSoon(clock.nowMs())) return latest;
            JSONObject refreshed = api.refreshToken(latest.refreshToken);
            NuvioSession.Token next = NuvioSession.Token.fromExchange(refreshed, latest.userId, clock.nowMs());
            if (isStale(expected)) throw new InterruptedException();
            activeToken = next;
            sink.persistToken(expected, next);
            return next;
        }
    }

    private <T> T callWithRefresh(int expected, NuvioSession.Token initial, Sink sink, ApiCall<T> call)
            throws Exception {
        if (isStale(expected) || Thread.currentThread().isInterrupted()) throw new InterruptedException();
        NuvioSession.Token current = latestToken(initial);
        try {
            return call.run(current);
        } catch (NuvioApi.Failure failure) {
            if (!NuvioApi.isJwtExpired(failure)) throw failure;
            NuvioSession.Token next;
            synchronized (refreshLock) {
                if (isStale(expected) || Thread.currentThread().isInterrupted()) throw new InterruptedException();
                NuvioSession.Token latest = latestToken(current);
                if (!latest.accessToken.equals(current.accessToken)) {
                    next = latest;
                } else {
                    JSONObject refreshed = api.refreshToken(current.refreshToken);
                    next = NuvioSession.Token.fromExchange(refreshed, current.userId, clock.nowMs());
                    if (isStale(expected)) throw new InterruptedException();
                    activeToken = next;
                    sink.persistToken(expected, next);
                }
            }
            return call.run(next);
        }
    }
}
