package com.gathin.tvhome;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import org.json.JSONArray;
import org.json.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.LongSupplier;

/** Opt-in foreground outbox that pushes watched/finished choices to Nuvio Supabase. */
final class FeedbackSync {
    private static final int PROFILE_ID = 1;
    private static final int MAX_BYTES = 512_000;
    private static final class NoSession extends Exception { }
    private static final class ConnectionChanged extends Exception { }

    interface Listener { void status(int message); }

    private final Context context;
    private final NuvioSession.FileStore store;
    private final ExecutorService worker;
    private final Executor main;
    private final Listener listener;
    private final LongSupplier elapsedClock;
    private volatile File noBackupDir;
    private volatile boolean enabled, closed, running, hydrated;
    private volatile int lastMessage = R.string.reco_sync_off;
    private JSONObject state = new JSONObject();
    private long attempted;
    private volatile int revision;

    FeedbackSync(Context context, Listener listener) {
        this(context.getApplicationContext(), null, NuvioSession.ATOMIC_STORE,
                Executors.newSingleThreadExecutor(), new Handler(Looper.getMainLooper())::post,
                listener, android.os.SystemClock::elapsedRealtime);
    }

    FeedbackSync(File dir, NuvioSession.FileStore store, ExecutorService worker, Executor main,
                 Listener listener, LongSupplier elapsedClock) {
        this(null, dir, store == null ? NuvioSession.ATOMIC_STORE : store,
                worker, main, listener, elapsedClock);
    }

    private FeedbackSync(Context context, File dir, NuvioSession.FileStore store,
                         ExecutorService worker, Executor main, Listener listener,
                         LongSupplier elapsedClock) {
        this.context = context;
        this.noBackupDir = dir;
        this.store = store;
        this.worker = worker;
        this.main = main;
        this.listener = listener;
        this.elapsedClock = elapsedClock;
        hydrate();
    }

    private File dir() {
        File dir = noBackupDir;
        if (dir == null) {
            dir = context.getNoBackupFilesDir();
            noBackupDir = dir;
        }
        return dir;
    }

    private File outboxFile() {
        return new File(dir(), "nuvio-feedback-outbox.json");
    }

    private void hydrate() {
        if (closed) return;
        worker.execute(() -> {
            if (closed) return;
            File base = dir();
            File legacy = new File(base, "stremio-feedback-outbox.json");
            if (store.exists(legacy)) store.delete(legacy);
            JSONObject loaded = new JSONObject();
            boolean loadedEnabled = false;
            try {
                File outbox = new File(base, "nuvio-feedback-outbox.json");
                if (store.exists(outbox) && store.length(outbox) <= MAX_BYTES) {
                    byte[] raw = store.read(outbox, MAX_BYTES);
                    loaded = new JSONObject(new String(raw, StandardCharsets.UTF_8));
                    loadedEnabled = loaded.optBoolean("enabled");
                }
            } catch (Exception ignored) {
                loaded = new JSONObject();
                loadedEnabled = false;
            }
            state = loaded;
            enabled = loadedEnabled;
            lastMessage = !loadedEnabled ? R.string.reco_sync_off
                    : state.optJSONObject("pending") != null && state.optJSONObject("pending").length() > 0
                    ? R.string.reco_sync_pending : R.string.reco_sync_done;
            hydrated = true;
        });
    }

    boolean enabled() { return enabled; }
    int statusMessage() { return running ? R.string.reco_sync_background : lastMessage; }

    void enable(JSONArray choices) {
        int version = ++revision;
        execute(() -> {
            if (version != revision || closed) return;
            NuvioSession session = createSession();
            NuvioSession.Token token = requireToken(session);
            String owner = token.fingerprint();
            if (!owner.equals(state.optString("account"))) state = new JSONObject().put("account", owner);
            state.put("enabled", true);
            enabled = true;
            for (int i = 0; i < choices.length(); i++) enqueue(choices.getJSONObject(i));
            if (version != revision || closed) return;
            save();
            drain(session, token);
        });
    }

    void disable() {
        enabled = false;
        revision++;
        execute(() -> {
            enabled = false;
            state.put("enabled", false).put("pending", new JSONObject());
            save();
            report(R.string.reco_sync_off);
        });
    }

    void choice(JSONObject choice) {
        if (hydrated && !enabled) return;
        revision++;
        execute(() -> {
            if (!enabled) return;
            if (FeedbackSyncPolicy.actions(choice.optString("decision")).length == 0) {
                enqueue(choice);
                if (pending().length() == 0) {
                    state.remove("last_failure");
                    lastMessage = R.string.reco_sync_done;
                }
                save();
                return;
            }
            enqueue(choice);
            save();
            NuvioSession session = createSession();
            NuvioSession.Token token = requireToken(session);
            checkOwner(token);
            drain(session, token);
        });
    }

    void cancelPending() {
        revision++;
        execute(() -> {
            state.put("pending", new JSONObject());
            save();
        });
    }

    void retry() {
        long now = elapsedClock.getAsLong();
        if ((hydrated && !enabled) || running || now - attempted < 60_000) return;
        attempted = now;
        execute(() -> {
            if (!enabled || pending().length() == 0) return;
            NuvioSession session = createSession();
            NuvioSession.Token token = requireToken(session);
            checkOwner(token);
            drain(session, token);
        });
    }

    private NuvioSession createSession() {
        return context != null ? new NuvioSession(context) : new NuvioSession(dir(), store);
    }

    private NuvioSession.Token requireToken(NuvioSession session) throws Exception {
        NuvioSession.Token token = session.load();
        if (token == null || !token.valid()) throw new NoSession();
        return token;
    }

    private void checkOwner(NuvioSession.Token token) throws Exception {
        if (!token.fingerprint().equals(state.optString("account"))) {
            enabled = false;
            state.put("enabled", false);
            save();
            throw new ConnectionChanged();
        }
    }

    private JSONObject pending() throws Exception {
        JSONObject pending = state.optJSONObject("pending");
        if (pending == null) {
            pending = new JSONObject();
            state.put("pending", pending);
        }
        return pending;
    }

    private void enqueue(JSONObject choice) throws Exception {
        FeedbackSyncPolicy.enqueue(pending(), choice);
    }

    private void drain(NuvioSession session, NuvioSession.Token token) throws Exception {
        int version = revision;
        List<String> keys = new ArrayList<>();
        Iterator<String> names = pending().keys();
        while (names.hasNext() && keys.size() < 20) keys.add(names.next());
        if (keys.isEmpty()) return;

        NuvioSession.Token active = token;
        if (active.expiredSoon(System.currentTimeMillis())) {
            JSONObject refreshed = NuvioApi.refreshToken(active.refreshToken);
            active = NuvioSession.Token.fromExchange(refreshed, active.userId, System.currentTimeMillis());
            session.save(active, false);
        }

        int failures = 0;
        String expectedFp = active.fingerprint();
        for (String key : keys) {
            if (closed || !enabled || version != revision || Thread.currentThread().isInterrupted()) return;
            NuvioSession.Token latest = session.load();
            if (latest == null || !expectedFp.equals(latest.fingerprint())) {
                enabled = false;
                state.put("enabled", false);
                save();
                throw new ConnectionChanged();
            }
            active = latest;
            JSONObject choice = pending().getJSONObject(key);
            try {
                JSONArray videos = null;
                if ("series".equals(choice.optString("type"))) {
                    JSONObject meta = NuvioApi.meta("series", choice.getString("id"));
                    videos = meta == null ? null : meta.optJSONArray("videos");
                }
                JSONArray rows = FeedbackSyncPolicy.nuvioWatchedItems(choice, videos, System.currentTimeMillis());
                try {
                    NuvioApi.pushWatchedItems(active.accessToken, PROFILE_ID, rows);
                } catch (NuvioApi.Failure failure) {
                    if (!NuvioApi.isJwtExpired(failure)) throw failure;
                    JSONObject refreshed = NuvioApi.refreshToken(active.refreshToken);
                    active = NuvioSession.Token.fromExchange(refreshed, active.userId, System.currentTimeMillis());
                    session.save(active, false);
                    NuvioApi.pushWatchedItems(active.accessToken, PROFILE_ID, rows);
                }
                pending().remove(key);
                save();
            } catch (Exception failure) {
                if (Thread.currentThread().isInterrupted()) throw failure;
                recordFailure("nuvio_watched", failure);
                failures++;
            }
        }
        if (pending().length() == 0) {
            state.remove("last_failure");
            save();
        }
        report(failures == 0 && pending().length() == 0 ? R.string.reco_sync_done : R.string.reco_sync_pending);
    }

    private void save() throws Exception {
        byte[] bytes = state.toString().getBytes(StandardCharsets.UTF_8);
        store.write(outboxFile(), bytes, MAX_BYTES);
    }

    private interface Work { void run() throws Exception; }

    private void recordFailure(String phase, Exception failure) {
        try {
            state.put("last_failure", new JSONObject()
                    .put("phase", phase)
                    .put("kind", failure.getClass().getSimpleName())
                    .put("code", failure instanceof NuvioApi.Failure ? ((NuvioApi.Failure) failure).code : 0)
                    .put("at", System.currentTimeMillis()));
            save();
        } catch (Exception ignored) { }
    }

    private void execute(Work work) {
        if (closed) return;
        worker.execute(() -> {
            running = true;
            try {
                work.run();
            } catch (Exception failure) {
                if (!closed && !Thread.currentThread().isInterrupted()) {
                    recordFailure("connection_or_storage", failure);
                    report(failure instanceof NoSession ? R.string.reco_sync_no_session
                            : failure instanceof ConnectionChanged ? R.string.reco_sync_connection_changed
                            : R.string.reco_sync_pending);
                }
            } finally {
                running = false;
            }
        });
    }

    private void report(int message) {
        lastMessage = message;
        main.execute(() -> { if (!closed) listener.status(message); });
    }

    void close() {
        closed = true;
        worker.shutdownNow();
    }
}
