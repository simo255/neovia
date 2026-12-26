package com.gathin.tvhome;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.LongSupplier;

/** Foreground-only Nuvio QR TV sign-in, Continue Watching, Library, Watched History, and Addon sync. */
final class NuvioResume {
    interface ViewingListener { void changed(JSONObject viewing); }
    interface AddonsListener { void changed(List<String> addonBases, String fingerprint); }

    private static final int PROFILE_ID = 1;
    private static final long META_TTL_MS = 6 * 3_600_000L;

    private static final class SessionSnapshot {
        final NuvioSession.Token token;
        final String fingerprint;
        final boolean sessionPending;
        final JSONObject viewing;
        final List<NuvioProgress.Item> watching, upcoming;
        final List<CatalogItem> libraryMovies, libraryShows;
        final List<String> addonBases;
        final long syncedAt, librarySyncedAt;

        SessionSnapshot(NuvioSession.Token token, String fingerprint, boolean sessionPending,
                        JSONObject viewing, List<NuvioProgress.Item> watching,
                        List<NuvioProgress.Item> upcoming, List<CatalogItem> libraryMovies,
                        List<CatalogItem> libraryShows, List<String> addonBases,
                        long syncedAt, long librarySyncedAt) {
            this.token = token;
            this.fingerprint = fingerprint;
            this.sessionPending = sessionPending;
            this.viewing = viewing;
            this.watching = watching;
            this.upcoming = upcoming;
            this.libraryMovies = libraryMovies;
            this.libraryShows = libraryShows;
            this.addonBases = addonBases;
            this.syncedAt = syncedAt;
            this.librarySyncedAt = librarySyncedAt;
        }
    }

    private final Activity activity;
    private final NuvioSession session;
    private final Handler mainHandler;
    private final Executor main;
    private final ExecutorService worker;
    private final ExecutorService pairing;
    private final LongSupplier elapsedClock;
    private final Map<String, JSONObject> metaCache = new LinkedHashMap<>();
    private final Map<String, Long> metaFetchedAt = new LinkedHashMap<>();
    private final AccountRefresh schedule = new AccountRefresh();

    private NuvioSession.Token token;
    private String fingerprint = "";
    private volatile boolean closed;
    private volatile int generation;
    private volatile int pairGeneration;
    private int pollCount;
    private long deadline;
    private Future<?> task, pairTask;
    private Runnable listener, poll;
    private ViewingListener viewingListener;
    private AddonsListener addonsListener;
    private JSONObject viewing = new JSONObject();
    private AlertDialog dialog;
    private boolean hydrating, hydrated;
    private AccountRefresh.Trigger pendingRefresh;

    boolean loading, failed, expired, sessionPending;
    long syncedAt, librarySyncedAt;
    List<NuvioProgress.Item> watching = new ArrayList<>(), upcoming = new ArrayList<>();
    List<CatalogItem> libraryMovies = new ArrayList<>(), libraryShows = new ArrayList<>();
    List<String> addonBases = new ArrayList<>();

    NuvioResume(Activity activity) {
        this.activity = activity;
        this.session = new NuvioSession(activity);
        this.mainHandler = new Handler(Looper.getMainLooper());
        this.main = mainHandler::post;
        this.worker = Executors.newSingleThreadExecutor();
        this.pairing = Executors.newSingleThreadExecutor();
        this.elapsedClock = SystemClock::elapsedRealtime;
        startHydration();
    }

    NuvioResume(NuvioSession session, ExecutorService worker, ExecutorService pairing,
                Executor main, LongSupplier elapsedClock) {
        this.activity = null;
        this.session = session;
        this.mainHandler = null;
        this.main = main;
        this.worker = worker;
        this.pairing = pairing;
        this.elapsedClock = elapsedClock;
        startHydration();
    }

    private void startHydration() {
        if (closed || hydrating) return;
        hydrating = true;
        sessionPending = true;
        int expected = generation;
        worker.execute(() -> {
            if (closed || generation != expected) return;
            SessionSnapshot snapshot = loadSessionSnapshot();
            main.execute(() -> {
                if (closed || generation != expected) return;
                hydrating = false;
                hydrated = true;
                token = snapshot.token;
                fingerprint = snapshot.fingerprint;
                sessionPending = snapshot.sessionPending;
                viewing = snapshot.viewing;
                watching = snapshot.watching;
                upcoming = snapshot.upcoming;
                syncedAt = snapshot.syncedAt;
                libraryMovies = snapshot.libraryMovies;
                libraryShows = snapshot.libraryShows;
                librarySyncedAt = snapshot.librarySyncedAt;
                addonBases = snapshot.addonBases;
                if (viewingListener != null) viewingListener.changed(viewing);
                if (addonsListener != null) addonsListener.changed(addonBases, fingerprint);
                publish();
                if (!sessionPending && pendingRefresh != null) {
                    AccountRefresh.Trigger next = pendingRefresh;
                    pendingRefresh = null;
                    refresh(next);
                }
            });
        });
    }

    private SessionSnapshot loadSessionSnapshot() {
        session.cleanLegacyFiles();
        NuvioSession.Token loadedToken;
        String loadedFp;
        try {
            loadedToken = session.load();
            loadedFp = loadedToken == null ? "" : loadedToken.fingerprint();
        } catch (NuvioSession.Unavailable failure) {
            return new SessionSnapshot(null, "", true, new JSONObject(),
                    new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                    new ArrayList<>(), 0, 0);
        } catch (Exception ignored) {
            return new SessionSnapshot(null, "", false, new JSONObject(),
                    new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                    new ArrayList<>(), 0, 0);
        }
        if (loadedToken == null || !loadedToken.valid()) {
            return new SessionSnapshot(loadedToken, loadedFp, false, new JSONObject(),
                    new ArrayList<>(), new ArrayList<>(), new ArrayList<>(), new ArrayList<>(),
                    new ArrayList<>(), 0, 0);
        }
        long now = System.currentTimeMillis();
        JSONObject loadedViewing = new JSONObject();
        List<NuvioProgress.Item> loadedWatching = new ArrayList<>(), loadedUpcoming = new ArrayList<>();
        List<CatalogItem> loadedLibMovies = new ArrayList<>(), loadedLibShows = new ArrayList<>();
        List<String> loadedAddons = new ArrayList<>();
        long loadedSyncedAt = 0, loadedLibrarySyncedAt = 0;
        try { loadedViewing = session.viewingCache(loadedFp); } catch (Exception ignored) { }
        try {
            JSONObject cache = session.resumeCache(loadedFp);
            loadedWatching = NuvioProgress.cached(cache.optJSONArray("watching"), false, now);
            loadedUpcoming = NuvioProgress.cached(cache.optJSONArray("upcoming"), true, now);
            loadedSyncedAt = cache.optLong("synced_at");
        } catch (Exception ignored) { }
        try {
            JSONObject cache = session.libraryCache(loadedFp);
            loadedLibMovies = CatalogItem.parse(cache.optJSONArray("movies") != null ? cache.optJSONArray("movies") : new JSONArray(),
                    "movie", false, java.util.Collections.emptySet());
            loadedLibShows = CatalogItem.parse(cache.optJSONArray("shows") != null ? cache.optJSONArray("shows") : new JSONArray(),
                    "series", false, java.util.Collections.emptySet());
            loadedLibrarySyncedAt = cache.optLong("synced_at");
        } catch (Exception ignored) { }
        try {
            JSONObject cache = session.addonsCache(loadedFp);
            JSONArray urls = cache.optJSONArray("bases");
            if (urls != null) for (int i = 0; i < urls.length(); i++) {
                String u = urls.optString(i);
                if (!u.isEmpty()) loadedAddons.add(u);
            }
        } catch (Exception ignored) { }
        return new SessionSnapshot(loadedToken, loadedFp, false, loadedViewing,
                loadedWatching, loadedUpcoming, loadedLibMovies, loadedLibShows,
                loadedAddons, loadedSyncedAt, loadedLibrarySyncedAt);
    }

    private static AccountRefresh.Trigger mergeTrigger(AccountRefresh.Trigger a, AccountRefresh.Trigger b) {
        if (a == null) return b;
        if (b == null) return a;
        if (a == AccountRefresh.Trigger.FORCE || b == AccountRefresh.Trigger.FORCE) return AccountRefresh.Trigger.FORCE;
        if (a == AccountRefresh.Trigger.FOREGROUND || b == AccountRefresh.Trigger.FOREGROUND) return AccountRefresh.Trigger.FOREGROUND;
        return AccountRefresh.Trigger.TICK;
    }

    void listen(Runnable listener) { this.listener = listener; }

    void observeViewing(ViewingListener listener) {
        viewingListener = listener;
        if (listener != null && hydrated) listener.changed(viewing);
    }

    void observeAddons(AddonsListener listener) {
        addonsListener = listener;
        if (listener != null && hydrated) listener.changed(addonBases, fingerprint);
    }

    boolean connected() { return token != null && token.valid(); }

    String fingerprint() { return fingerprint; }

    List<NuvioProgress.Item> items(boolean future) {
        if (!future) return watching;
        List<NuvioProgress.Item> current = new ArrayList<>();
        long now = System.currentTimeMillis();
        for (NuvioProgress.Item item : upcoming) if (item.release > now) current.add(item);
        return current;
    }

    List<CatalogItem> library(boolean shows) { return shows ? libraryShows : libraryMovies; }

    private void publish() { if (!closed && listener != null) listener.run(); }

    void refresh(AccountRefresh.Trigger trigger) {
        if (closed) return;
        if (hydrating) {
            pendingRefresh = mergeTrigger(pendingRefresh, trigger);
            return;
        }
        if (sessionPending) {
            pendingRefresh = mergeTrigger(pendingRefresh, trigger);
            startHydration();
            return;
        }
        long elapsed = elapsedClock.getAsLong();
        if (loading || !connected() || !schedule.due(trigger, elapsed)) return;
        schedule.started(elapsed);
        loading = true;
        failed = false;
        publish();
        int expected = generation;
        NuvioSession.Token currentToken = token;
        String currentFp = fingerprint;
        JSONObject previousViewing = viewing;
        long now = System.currentTimeMillis();
        task = worker.submit(() -> {
            try {
                NuvioSession.Token active = ensureFreshToken(currentToken);
                if (active != currentToken) persistToken(expected, active);

                JSONArray progressRows = callWithRefresh(active, t -> NuvioApi.watchProgress(t.accessToken, PROFILE_ID));
                active = latestToken(active);
                JSONArray watchedRows = callWithRefresh(active, t -> NuvioApi.watchedItems(t.accessToken, PROFILE_ID));
                active = latestToken(active);
                JSONArray libraryRows = callWithRefresh(active, t -> NuvioApi.library(t.accessToken, PROFILE_ID));
                active = latestToken(active);
                List<String> nextAddons = addonBases;
                try {
                    String owner = callWithRefresh(active, t -> NuvioApi.syncOwner(t.accessToken));
                    active = latestToken(active);
                    JSONArray addonRows = callWithRefresh(active, t -> NuvioApi.addons(t.accessToken, owner, PROFILE_ID));
                    nextAddons = NuvioAddons.fromSupabase(addonRows);
                } catch (Exception ignored) { /* Addon list failure must not discard Continue/Library sync. */ }

                Map<String, JSONObject> libMap = NuvioProgress.libraryMap(libraryRows);
                List<CatalogItem> nextLibMovies = NuvioProgress.libraryItems(libraryRows, "movie");
                List<CatalogItem> nextLibShows = NuvioProgress.libraryItems(libraryRows, "series");

                // Immediate movie exclusions before metadata lookups.
                JSONObject movieViewing = NuvioViewing.update(previousViewing, watchedRows,
                        java.util.Collections.emptyMap(), LocalDate.now());
                boolean moviesChanged = !NuvioViewing.sameEvidence(previousViewing, movieViewing);
                if (moviesChanged && persistViewing(expected, currentFp, movieViewing)) {
                    main.execute(() -> {
                        if (closed || generation != expected) return;
                        viewing = movieViewing;
                        if (viewingListener != null) viewingListener.changed(viewing);
                    });
                }

                Map<String, JSONObject> meta = new LinkedHashMap<>();
                for (NuvioProgress.Lookup lookup : NuvioProgress.lookups(progressRows, watchedRows, libMap, now)) {
                    if (Thread.currentThread().isInterrupted()) return;
                    String key = lookup.key();
                    try {
                        Long fetched = metaFetchedAt.get(key);
                        if (!metaCache.containsKey(key) || fetched == null || now - fetched >= META_TTL_MS) {
                            JSONObject fetchedMeta = NuvioApi.meta(lookup.type, lookup.id);
                            if (fetchedMeta != null) {
                                metaCache.put(key, fetchedMeta);
                                metaFetchedAt.put(key, now);
                                while (metaCache.size() > 48) {
                                    String first = metaCache.keySet().iterator().next();
                                    metaCache.remove(first);
                                    metaFetchedAt.remove(first);
                                }
                            }
                        }
                        if (metaCache.containsKey(key)) meta.put(key, metaCache.get(key));
                    } catch (InterruptedException interrupted) {
                        return;
                    } catch (Exception ignored) {
                        if (metaCache.containsKey(key)) meta.put(key, metaCache.get(key));
                    }
                }

                List<NuvioProgress.Item> nextWatching = NuvioProgress.build(progressRows, watchedRows, libMap, meta, false, now);
                List<NuvioProgress.Item> nextUpcoming = NuvioProgress.build(progressRows, watchedRows, libMap, meta, true, now);
                JSONObject nextViewing = NuvioViewing.update(movieViewing, watchedRows, meta, LocalDate.now());
                boolean seriesChanged = !NuvioViewing.sameEvidence(movieViewing, nextViewing);

                JSONObject resumeJson = new JSONObject()
                        .put("watching", NuvioProgress.json(nextWatching))
                        .put("upcoming", NuvioProgress.json(nextUpcoming))
                        .put("synced_at", now);
                JSONObject libJson = new JSONObject()
                        .put("movies", CatalogItem.json(nextLibMovies))
                        .put("shows", CatalogItem.json(nextLibShows))
                        .put("synced_at", now);
                JSONObject addonsJson = new JSONObject()
                        .put("bases", new JSONArray(nextAddons))
                        .put("synced_at", now);

                synchronized (session) {
                    if (closed || generation != expected) return;
                    try { if (seriesChanged) session.viewingCache(currentFp, nextViewing); } catch (Exception ignored) { }
                    try { session.resumeCache(currentFp, resumeJson); } catch (Exception ignored) { }
                    try { session.libraryCache(currentFp, libJson); } catch (Exception ignored) { }
                    try { session.addonsCache(currentFp, addonsJson); } catch (Exception ignored) { }
                }

                List<String> finalAddons = nextAddons;
                boolean addonsChanged = !finalAddons.equals(addonBases);
                NuvioSession.Token finalToken = active;
                main.execute(() -> {
                    if (closed || generation != expected) return;
                    token = finalToken;
                    watching = nextWatching;
                    upcoming = nextUpcoming;
                    libraryMovies = nextLibMovies;
                    libraryShows = nextLibShows;
                    addonBases = finalAddons;
                    syncedAt = now;
                    librarySyncedAt = now;
                    loading = false;
                    failed = false;
                    expired = false;
                    schedule.succeeded();
                    if (seriesChanged) {
                        viewing = nextViewing;
                        if (viewingListener != null) viewingListener.changed(viewing);
                    }
                    if ((addonsChanged || trigger == AccountRefresh.Trigger.FORCE) && addonsListener != null) {
                        addonsListener.changed(addonBases, fingerprint);
                    }
                    publish();
                });
            } catch (Exception failure) {
                main.execute(() -> {
                    if (closed || generation != expected) return;
                    loading = false;
                    failed = true;
                    int code = failure instanceof NuvioApi.Failure ? ((NuvioApi.Failure) failure).code : -1;
                    schedule.failed(elapsedClock.getAsLong(), code);
                    if (failure instanceof NuvioApi.Failure && NuvioApi.isInvalidRefresh((NuvioApi.Failure) failure)) {
                        disconnect();
                        expired = true;
                        failed = true;
                    }
                    publish();
                });
            }
        });
    }

    private interface ApiCall<T> { T run(NuvioSession.Token t) throws Exception; }

    private NuvioSession.Token ensureFreshToken(NuvioSession.Token current) throws Exception {
        if (!current.expiredSoon(System.currentTimeMillis())) return current;
        JSONObject refreshed = NuvioApi.refreshToken(current.refreshToken);
        return NuvioSession.Token.fromExchange(refreshed, current.userId, System.currentTimeMillis());
    }

    private NuvioSession.Token latestToken(NuvioSession.Token fallback) {
        return token != null && token.valid() ? token : fallback;
    }

    private <T> T callWithRefresh(NuvioSession.Token initial, ApiCall<T> call) throws Exception {
        NuvioSession.Token current = latestToken(initial);
        try {
            return call.run(current);
        } catch (NuvioApi.Failure failure) {
            if (!NuvioApi.isJwtExpired(failure)) throw failure;
            JSONObject refreshed = NuvioApi.refreshToken(current.refreshToken);
            NuvioSession.Token next = NuvioSession.Token.fromExchange(refreshed, current.userId, System.currentTimeMillis());
            persistToken(generation, next);
            return call.run(next);
        }
    }

    private void persistToken(int expected, NuvioSession.Token next) {
        synchronized (session) {
            if (closed || generation != expected) return;
            try { session.save(next, false); } catch (Exception ignored) { }
            token = next;
        }
    }

    private boolean persistViewing(int expected, String fp, JSONObject data) {
        synchronized (session) {
            if (closed || generation != expected) return false;
            try { session.viewingCache(fp, data); } catch (Exception ignored) { }
            return true;
        }
    }

    void disconnect() {
        int expected = ++generation;
        hydrating = false;
        hydrated = true;
        pendingRefresh = null;
        pause();
        if (task != null) task.cancel(true);
        sessionPending = false;
        token = null;
        fingerprint = "";
        watching.clear();
        upcoming.clear();
        libraryMovies.clear();
        libraryShows.clear();
        addonBases.clear();
        syncedAt = 0;
        librarySyncedAt = 0;
        schedule.reset();
        loading = false;
        failed = false;
        expired = false;
        viewing = new JSONObject();
        if (!closed) {
            worker.execute(() -> {
                synchronized (session) {
                    if (closed || generation != expected) return;
                    session.clear();
                }
            });
        }
        if (viewingListener != null) viewingListener.changed(viewing);
        if (addonsListener != null) addonsListener.changed(addonBases, fingerprint);
        publish();
    }

    void connect() {
        if (closed) return;
        if (connected()) {
            new AlertDialog.Builder(activity, R.style.Theme_TvHome_Dialog)
                    .setTitle(R.string.nuvio_disconnect)
                    .setMessage(R.string.nuvio_disconnect_detail)
                    .setPositiveButton(R.string.nuvio_disconnect, (d, w) -> disconnect())
                    .setNegativeButton(R.string.done, null)
                    .show();
            return;
        }
        pause();
        LinearLayout content = new LinearLayout(activity);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER);
        int pad = dp(18);
        content.setPadding(pad, pad, pad, pad);
        ImageView image = new ImageView(activity);
        image.setContentDescription(activity.getString(R.string.nuvio_qr_description));
        image.setBackgroundColor(Color.WHITE);
        image.setPadding(dp(8), dp(8), dp(8), dp(8));
        content.addView(image, new LinearLayout.LayoutParams(dp(200), dp(200)));
        TextView label = new TextView(activity);
        label.setTextColor(Color.WHITE);
        label.setTextSize(15);
        label.setGravity(Gravity.CENTER);
        label.setPadding(0, dp(12), 0, 0);
        content.addView(label, new LinearLayout.LayoutParams(-1, -2));

        dialog = new AlertDialog.Builder(activity, R.style.Theme_TvHome_Dialog)
                .setTitle(R.string.nuvio_connect)
                .setView(content)
                .setPositiveButton(R.string.nuvio_new_code, null)
                .setNegativeButton(R.string.done, null)
                .create();
        dialog.setOnDismissListener(d -> cancelPair());
        dialog.show();
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> startPair(image, label));
        startPair(image, label);
    }

    private int dp(int value) {
        return Math.round(value * activity.getResources().getDisplayMetrics().density);
    }

    private boolean currentPair(int expected) {
        return !closed && expected == pairGeneration && dialog != null && dialog.isShowing();
    }

    private void startPair(ImageView image, TextView label) {
        cancelPair();
        int expected = pairGeneration;
        deadline = SystemClock.elapsedRealtime() + 180_000L;
        pollCount = 0;
        image.setImageDrawable(null);
        label.setText(R.string.nuvio_pair_loading);
        pairTask = pairing.submit(() -> {
            try {
                byte[] nonceBytes = new byte[24];
                new SecureRandom().nextBytes(nonceBytes);
                String deviceNonce = Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes);
                String deviceName = Build.MODEL != null && !Build.MODEL.trim().isEmpty() ? Build.MODEL : "Neovia TV";
                JSONObject started = NuvioApi.startTvLogin(deviceNonce, deviceName);
                String code = started.getString("code");
                String webUrl = started.optString("web_url", NuvioApi.TV_LOGIN_WEB_BASE_URL + "?code=" + code);
                int intervalSec = Math.max(2, Math.min(10, started.optInt("poll_interval_seconds", 3)));
                Bitmap qr = null;
                try { qr = QrMatrix.toBitmap(webUrl, dp(200)); } catch (Exception ignored) { }
                Bitmap finalQr = qr;
                main.execute(() -> {
                    if (!currentPair(expected)) return;
                    if (finalQr != null) image.setImageBitmap(finalQr);
                    label.setText(activity.getString(R.string.nuvio_pair_instructions, webUrl, code));
                    schedulePoll(code, deviceNonce, intervalSec * 1000L, expected, label);
                });
            } catch (Exception ignored) {
                main.execute(() -> {
                    if (currentPair(expected)) label.setText(R.string.nuvio_pair_error);
                });
            }
        });
    }

    private void schedulePoll(String code, String deviceNonce, long intervalMs, int expected, TextView label) {
        if (!currentPair(expected)) return;
        if (++pollCount > 60 || elapsedClock.getAsLong() >= deadline) {
            label.setText(R.string.nuvio_pair_expired);
            return;
        }
        poll = () -> {
            if (!currentPair(expected)) return;
            pairTask = pairing.submit(() -> {
                try {
                    JSONObject polled = NuvioApi.pollTvLogin(code, deviceNonce);
                    String status = polled.optString("status", "").toLowerCase(Locale.ROOT);
                    if ("approved".equals(status) || "completed".equals(status) || "authorized".equals(status)) {
                        JSONObject exchanged = NuvioApi.exchangeTvLogin(code, deviceNonce);
                        NuvioSession.Token next = NuvioSession.Token.fromExchange(exchanged, "", System.currentTimeMillis());
                        if (!next.valid()) throw new Exception("Invalid token");
                        String fp = next.fingerprint();
                        synchronized (session) {
                            if (closed || expected != pairGeneration) return;
                            session.save(next, true);
                        }
                        main.execute(() -> {
                            if (!currentPair(expected)) return;
                            generation++;
                            hydrating = false;
                            hydrated = true;
                            pendingRefresh = null;
                            token = next;
                            fingerprint = fp;
                            sessionPending = false;
                            expired = false;
                            failed = false;
                            watching.clear();
                            upcoming.clear();
                            libraryMovies.clear();
                            libraryShows.clear();
                            addonBases.clear();
                            syncedAt = 0;
                            librarySyncedAt = 0;
                            viewing = new JSONObject();
                            schedule.reset();
                            dialog.dismiss();
                            publish();
                            refresh(AccountRefresh.Trigger.FORCE);
                        });
                    } else if ("expired".equals(status) || "denied".equals(status) || "cancelled".equals(status)) {
                        main.execute(() -> {
                            if (currentPair(expected)) label.setText(R.string.nuvio_pair_expired);
                        });
                    } else {
                        long nextInterval = Math.max(2000L, polled.optInt("poll_interval_seconds", (int) (intervalMs / 1000L)) * 1000L);
                        main.execute(() -> schedulePoll(code, deviceNonce, nextInterval, expected, label));
                    }
                } catch (Exception ignored) {
                    main.execute(() -> {
                        if (currentPair(expected)) label.setText(R.string.nuvio_pair_error);
                    });
                }
            });
        };
        if (mainHandler != null) mainHandler.postDelayed(poll, intervalMs);
    }

    private void cancelPair() {
        pairGeneration++;
        if (poll != null && mainHandler != null) mainHandler.removeCallbacks(poll);
        if (pairTask != null) pairTask.cancel(true);
    }

    void pause() {
        cancelPair();
        if (dialog != null) { dialog.dismiss(); dialog = null; }
    }

    void close() {
        closed = true;
        generation++;
        pause();
        listener = null;
        viewingListener = null;
        addonsListener = null;
        worker.shutdownNow();
        pairing.shutdownNow();
    }
}
