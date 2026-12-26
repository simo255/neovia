package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.LocalDate;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.AbstractExecutorService;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;

import static org.junit.Assert.*;

public class StartupHydrationTest {
    @Rule public TemporaryFolder temp = new TemporaryFolder();

    private static final SecretKey TEST_KEY = new SecretKeySpec(
            "0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8), "AES");

    /** Deterministic single-threaded manual ExecutorService that runs tasks on a background worker thread. */
    private static final class ManualWorker extends AbstractExecutorService {
        final Queue<Runnable> queue = new ArrayDeque<>();
        private boolean shutdown;

        @Override public void execute(Runnable command) {
            if (!shutdown) queue.add(command);
        }

        int pending() { return queue.size(); }

        void runNextOnBackgroundThread() throws Exception {
            Runnable task = queue.poll();
            assertNotNull("Expected queued worker task", task);
            runOnBg(task);
        }

        void drainOnBackgroundThread() throws Exception {
            while (!queue.isEmpty()) runNextOnBackgroundThread();
        }

        private static void runOnBg(Runnable task) throws Exception {
            AtomicReference<Throwable> error = new AtomicReference<>();
            Thread t = new Thread(() -> {
                try { task.run(); } catch (Throwable e) { error.set(e); }
            }, "test-worker");
            t.start();
            t.join(5_000);
            assertFalse("Worker task timed out", t.isAlive());
            if (error.get() != null) {
                if (error.get() instanceof Exception) throw (Exception) error.get();
                throw new AssertionError(error.get());
            }
        }

        @Override public void shutdown() { shutdown = true; }
        @Override public List<Runnable> shutdownNow() { shutdown = true; List<Runnable> r = new ArrayList<>(queue); queue.clear(); return r; }
        @Override public boolean isShutdown() { return shutdown; }
        @Override public boolean isTerminated() { return shutdown && queue.isEmpty(); }
        @Override public boolean awaitTermination(long timeout, TimeUnit unit) { return true; }
    }

    /** Deterministic manual main-thread Executor. */
    private static final class ManualMain implements Executor {
        final Queue<Runnable> queue = new ArrayDeque<>();
        @Override public void execute(Runnable command) { queue.add(command); }
        void drain() { while (!queue.isEmpty()) queue.poll().run(); }
    }

    /** Plain JVM FileStore that fails immediately if any I/O is performed on the forbidden UI thread. */
    private static final class ThreadGuardedFileStore implements NuvioSession.FileStore {
        private volatile Thread forbiddenThread;
        final AtomicInteger ioCount = new AtomicInteger();

        void forbidCurrentThread() { forbiddenThread = Thread.currentThread(); }
        void allowAllThreads() { forbiddenThread = null; }

        private void check(String op, File file) {
            ioCount.incrementAndGet();
            if (forbiddenThread != null && Thread.currentThread() == forbiddenThread) {
                fail("Synchronous disk " + op + " on calling thread for " + file.getName());
            }
        }

        @Override public boolean exists(File file) {
            check("exists", file);
            return file.exists();
        }

        @Override public long length(File file) {
            check("length", file);
            return file.length();
        }

        @Override public byte[] read(File file, int limit) throws Exception {
            check("read", file);
            byte[] bytes = Files.readAllBytes(file.toPath());
            if (bytes.length > limit) throw new Exception("Cache limit");
            return bytes;
        }

        @Override public void write(File file, byte[] bytes, int limit) throws Exception {
            check("write", file);
            if (bytes.length > limit) throw new Exception("Cache limit");
            File parent = file.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            Files.write(file.toPath(), bytes);
        }

        @Override public void delete(File file) {
            check("delete", file);
            file.delete();
        }
    }

    private static CatalogItem movie(String id, String name) throws Exception {
        return new CatalogItem(new JSONObject()
                .put("id", id)
                .put("type", "movie")
                .put("name", name)
                .put("year", "2026")
                .put("genres", new JSONArray().put("Drama")));
    }

    @Test public void constructorsPerformZeroSynchronousFileIoOnCallingThread() throws Exception {
        File noBackup = temp.newFolder("no_backup");
        File filesDir = temp.newFolder("files");
        File cacheDir = temp.newFolder("cache");

        // Seed legacy and cache files on disk before construction.
        File legacySession = new File(noBackup, "stremio-session.json");
        File legacyOutbox = new File(noBackup, "stremio-feedback-outbox.json");
        Files.write(legacySession.toPath(), "{}".getBytes(StandardCharsets.UTF_8));
        Files.write(legacyOutbox.toPath(), "{}".getBytes(StandardCharsets.UTF_8));
        Files.write(new File(filesDir, "recommendations-config.json").toPath(),
                new JSONObject().put("recommendation_options", new JSONObject().put("enhanced", true))
                        .toString().getBytes(StandardCharsets.UTF_8));

        ThreadGuardedFileStore store = new ThreadGuardedFileStore();
        store.forbidCurrentThread();

        ManualWorker nuvioWorker = new ManualWorker();
        ManualWorker nuvioPairing = new ManualWorker();
        ManualWorker syncWorker = new ManualWorker();
        ManualWorker repoWorker = new ManualWorker();
        ManualWorker publicWorker = new ManualWorker();
        ManualMain main = new ManualMain();

        NuvioSession session = new NuvioSession(noBackup, store, () -> TEST_KEY);
        FeedbackSync feedbackSync = new FeedbackSync(noBackup, store, syncWorker, main, msg -> { }, () -> 100_000L);
        RecommendationRepository repo = new RecommendationRepository(filesDir, cacheDir, store,
                repoWorker, publicWorker, main, feedbackSync, () -> 100_000L);
        NuvioResume resume = new NuvioResume(session, nuvioWorker, nuvioPairing, main, () -> 100_000L);

        // Zero I/O happened on the calling thread during construction.
        assertEquals(0, store.ioCount.get());
        assertTrue("Legacy session file must not be deleted on calling thread", legacySession.exists());
        assertTrue("Legacy outbox file must not be deleted on calling thread", legacyOutbox.exists());
        assertFalse("posterDir must not be created on calling thread", new File(cacheDir, "posters").exists());

        // Running background workers completes hydration and legacy cleanup.
        nuvioWorker.drainOnBackgroundThread();
        syncWorker.drainOnBackgroundThread();
        repoWorker.drainOnBackgroundThread();
        main.drain();

        assertFalse("Legacy session file should be deleted during hydration", legacySession.exists());
        assertFalse("Legacy outbox file should be deleted during hydration", legacyOutbox.exists());
        assertTrue("posterDir should be created during hydration", new File(cacheDir, "posters").isDirectory());
        assertTrue("enhanced config should be hydrated", repo.enhanced());

        resume.close();
        repo.close();
    }

    @Test public void nuvioResumeHydratesCachesOffMainThreadAndDisconnectInvalidatesStaleHydration() throws Exception {
        File noBackup = temp.newFolder("nuvio");
        ThreadGuardedFileStore store = new ThreadGuardedFileStore();

        NuvioSession writer = new NuvioSession(noBackup, store, () -> TEST_KEY);
        NuvioSession.Token token = new NuvioSession.Token("access-tok", "refresh-tok",
                System.currentTimeMillis() + 3_600_000L, "user-42");
        String fp = token.fingerprint();
        writer.save(token, false);
        writer.viewingCache(fp, new JSONObject().put("movies", new JSONArray()
                .put(new JSONObject().put("id", "tt111").put("type", "movie"))));
        writer.resumeCache(fp, new JSONObject()
                .put("watching", new JSONArray().put(new JSONObject()
                        .put("id", "tt222").put("type", "movie").put("name", "Continue Movie")
                        .put("position", 600_000).put("duration", 3_600_000)))
                .put("upcoming", new JSONArray())
                .put("synced_at", 12345L));
        writer.libraryCache(fp, new JSONObject()
                .put("movies", new JSONArray().put(movie("tt333", "Library Movie").json()))
                .put("shows", new JSONArray())
                .put("synced_at", 12345L));
        writer.addonsCache(fp, new JSONObject()
                .put("bases", new JSONArray().put("https://addon.example.com/"))
                .put("synced_at", 12345L));

        // 1. Normal async hydration populates all caches and notifies observers after hydration.
        store.forbidCurrentThread();
        ManualWorker worker = new ManualWorker();
        ManualWorker pairing = new ManualWorker();
        ManualMain main = new ManualMain();
        NuvioSession session = new NuvioSession(noBackup, store, () -> TEST_KEY);
        NuvioResume resume = new NuvioResume(session, worker, pairing, main, () -> 100_000L);

        AtomicInteger viewingCallbacks = new AtomicInteger();
        AtomicInteger addonCallbacks = new AtomicInteger();
        resume.observeViewing(v -> viewingCallbacks.incrementAndGet());
        resume.observeAddons((bases, f) -> addonCallbacks.incrementAndGet());
        assertEquals("Observers should wait for hydration", 0, viewingCallbacks.get());
        assertEquals("Observers should wait for hydration", 0, addonCallbacks.get());
        assertTrue(resume.sessionPending);

        worker.drainOnBackgroundThread();
        main.drain();

        assertTrue(resume.connected());
        assertFalse(resume.sessionPending);
        assertEquals(1, viewingCallbacks.get());
        assertEquals(1, addonCallbacks.get());
        assertEquals(1, resume.items(false).size());
        assertEquals(1, resume.library(false).size());
        assertEquals(Collections.singletonList("https://addon.example.com/"), resume.addonBases);
        resume.close();

        // 2. disconnect() while hydration is in flight must prevent stale hydration from restoring state
        //    and must clear session files on worker (never on the calling thread).
        ManualWorker worker2 = new ManualWorker();
        ManualWorker pairing2 = new ManualWorker();
        ManualMain main2 = new ManualMain();
        NuvioResume resume2 = new NuvioResume(new NuvioSession(noBackup, store, () -> TEST_KEY),
                worker2, pairing2, main2, () -> 100_000L);

        // Worker finishes reading session and queues main-thread callback, but main hasn't run yet.
        worker2.drainOnBackgroundThread();
        assertFalse(main2.queue.isEmpty());

        // User disconnects on UI thread before stale hydration callback runs.
        resume2.disconnect();
        assertFalse(resume2.connected());
        assertEquals(1, worker2.pending()); // session.clear() queued on worker

        // Stale hydration callback runs on main thread — must be ignored due to generation bump.
        main2.drain();
        assertFalse("Stale hydration must not restore disconnected session", resume2.connected());
        assertTrue(resume2.items(false).isEmpty());
        assertTrue(resume2.addonBases.isEmpty());

        // Drain worker to execute session.clear() off the main thread.
        worker2.drainOnBackgroundThread();
        assertFalse(new File(noBackup, "nuvio-session.json").exists());
        assertFalse(new File(noBackup, "nuvio-resume-cache.json").exists());
        resume2.close();
    }

    @Test public void repositoryQueuesRefreshUntilHydratedAndReadsNuvioCacheAndViewingOffMainThread() throws Exception {
        File filesDir = temp.newFolder("repo_files");
        File cacheDir = temp.newFolder("repo_cache");
        long now = System.currentTimeMillis();

        // Seed config (enhanced = true, watched movie tt900), trending, recent, and nuvio catalogs caches.
        Files.write(new File(filesDir, "recommendations-config.json").toPath(),
                new JSONObject()
                        .put("watched_movie_ids", new JSONArray().put("tt900"))
                        .put("recommendation_options", new JSONObject().put("enhanced", true))
                        .toString().getBytes(StandardCharsets.UTF_8));
        Files.write(new File(filesDir, "trending-cache.json").toPath(),
                new JSONObject()
                        .put("account", "cinemeta-popular-v1")
                        .put("source", CatalogSource.TRENDING)
                        .put("synced_at", now)
                        .put("movies", new JSONArray().put(movie("tt100", "Trending A").json()).put(movie("tt900", "Watched").json()))
                        .put("shows", new JSONArray())
                        .toString().getBytes(StandardCharsets.UTF_8));
        Files.write(new File(filesDir, "recent-cache.json").toPath(),
                new JSONObject()
                        .put("account", "cinemeta-discovery-v2-" + LocalDate.now().getYear())
                        .put("source", CatalogSource.RECENT)
                        .put("synced_at", now)
                        .put("movies", new JSONArray().put(movie("tt200", "Discover A").json()))
                        .put("shows", new JSONArray())
                        .toString().getBytes(StandardCharsets.UTF_8));
        Files.write(new File(filesDir, "nuvio-catalogs-cache.json").toPath(),
                new JSONObject()
                        .put("account", "nuvio-fp1")
                        .put("source", CatalogSource.NUVIO_CATALOGS)
                        .put("synced_at", now)
                        .put("movies", new JSONArray().put(movie("tt300", "Addon A").json()).put(movie("tt301", "Addon Watched").json()))
                        .put("shows", new JSONArray())
                        .toString().getBytes(StandardCharsets.UTF_8));

        ThreadGuardedFileStore store = new ThreadGuardedFileStore();
        store.forbidCurrentThread();
        ManualWorker worker = new ManualWorker();
        ManualWorker publicWorker = new ManualWorker();
        ManualMain main = new ManualMain();

        RecommendationRepository repo = new RecommendationRepository(filesDir, cacheDir, store,
                worker, publicWorker, main, null, () -> 100_000L);

        AtomicBoolean hydratedCallbackFired = new AtomicBoolean();
        AtomicBoolean enhancedInCallback = new AtomicBoolean();
        repo.onHydrated(() -> {
            hydratedCallbackFired.set(true);
            enhancedInCallback.set(repo.enhanced());
        });

        // Call refresh() before hydration finishes — must be queued, not dispatched to publicWorker.
        repo.refresh(CatalogSource.TRENDING, false);
        repo.refresh(CatalogSource.RECENT, false);
        assertEquals(0, publicWorker.pending());

        // Drain hydration.
        worker.drainOnBackgroundThread();
        main.drain();

        assertTrue(hydratedCallbackFired.get());
        assertTrue(enhancedInCallback.get());
        assertEquals(1, repo.feed(CatalogSource.TRENDING, false).movies.size());
        assertEquals("tt100", repo.feed(CatalogSource.TRENDING, false).movies.get(0).id);
        assertEquals(1, repo.feed(CatalogSource.RECENT, false).movies.size());
        // Fresh synced_at from cache means queued non-force refreshes did not trigger network fetches.
        assertEquals(0, publicWorker.pending());

        // setNuvioAddons reads nuvio-catalogs-cache.json on worker (zero UI thread I/O).
        repo.setNuvioAddons(Collections.singletonList("https://addon.example.com/"), "fp1");
        assertEquals(0, repo.feed(CatalogSource.NUVIO_CATALOGS, false).movies.size());
        worker.runNextOnBackgroundThread(); // reads nuvio-catalogs-cache.json
        main.drain();
        assertEquals(2, repo.feed(CatalogSource.NUVIO_CATALOGS, false).movies.size());

        // observe() computes observedMovies on worker; stale observe() is discarded.
        JSONObject staleViewing = new JSONObject().put("movies", new JSONArray()
                .put(new JSONObject().put("id", "tt300").put("type", "movie")));
        JSONObject freshViewing = new JSONObject().put("movies", new JSONArray()
                .put(new JSONObject().put("id", "tt301").put("type", "movie")));
        repo.observe(staleViewing);
        repo.observe(freshViewing);
        worker.drainOnBackgroundThread();
        main.drain();

        List<CatalogItem> filtered = repo.feed(CatalogSource.NUVIO_CATALOGS, false).movies;
        assertEquals(1, filtered.size());
        assertEquals("tt300", filtered.get(0).id);

        repo.close();
    }

    @Test public void earlyFeedbackActionsMergeWithHydratedEntriesWithoutLoss() throws Exception {
        File filesDir = temp.newFolder("fb_files");
        File cacheDir = temp.newFolder("fb_cache");

        // Pre-populate recommendation-feedback.json with an existing entry.
        JSONObject existing = new JSONObject()
                .put("account", "public")
                .put("entries", new JSONArray().put(new JSONObject()
                        .put("id", "tt100").put("type", "movie").put("name", "Existing")
                        .put("genre", "Drama").put("genres", new JSONArray().put("Drama"))
                        .put("cast", new JSONArray()).put("directors", new JSONArray())
                        .put("decision", RecommendationTaste.MORE)));
        Files.write(new File(filesDir, "recommendation-feedback.json").toPath(),
                existing.toString().getBytes(StandardCharsets.UTF_8));

        ThreadGuardedFileStore store = new ThreadGuardedFileStore();
        store.forbidCurrentThread();
        ManualWorker worker = new ManualWorker();
        ManualWorker publicWorker = new ManualWorker();
        ManualMain main = new ManualMain();

        RecommendationRepository repo = new RecommendationRepository(filesDir, cacheDir, store,
                worker, publicWorker, main, null, () -> 100_000L);

        // User chooses an item BEFORE hydration finishes.
        assertTrue(repo.choose(movie("tt200", "Early Choice"), RecommendationTaste.HIDE));

        // Closing immediately must still drain the queued write and preserve both choices.
        repo.close();
        worker.drainOnBackgroundThread();
        main.drain();

        // Read back from disk to verify both tt100 and tt200 were preserved.
        JSONObject persisted = new JSONObject(new String(
                Files.readAllBytes(new File(filesDir, "recommendation-feedback.json").toPath()),
                StandardCharsets.UTF_8));
        assertEquals(2, persisted.getJSONArray("entries").length());
        assertEquals("tt100", persisted.getJSONArray("entries").getJSONObject(0).getString("id"));
        assertEquals("tt200", persisted.getJSONArray("entries").getJSONObject(1).getString("id"));
        repo.close();

        // Now verify resetFeedback() before hydration does not resurrect disk entries.
        ManualWorker worker2 = new ManualWorker();
        ManualMain main2 = new ManualMain();
        RecommendationRepository repo2 = new RecommendationRepository(filesDir, cacheDir, store,
                worker2, publicWorker, main2, null, () -> 100_000L);
        assertTrue(repo2.resetFeedback());
        worker2.drainOnBackgroundThread();
        main2.drain();

        JSONObject afterReset = new JSONObject(new String(
                Files.readAllBytes(new File(filesDir, "recommendation-feedback.json").toPath()),
                StandardCharsets.UTF_8));
        assertEquals(0, afterReset.getJSONArray("entries").length());
        repo2.close();
    }

    @Test public void feedbackSyncPreservesPreHydrationChoiceAndDisableOrdering() throws Exception {
        File noBackup = temp.newFolder("sync_dir");
        File outbox = new File(noBackup, "nuvio-feedback-outbox.json");
        JSONObject initial = new JSONObject()
                .put("account", "fp1")
                .put("enabled", true)
                .put("pending", new JSONObject().put("movie:tt100:watched", new JSONObject()
                        .put("id", "tt100").put("type", "movie").put("decision", RecommendationTaste.SEEN)));
        Files.write(outbox.toPath(), initial.toString().getBytes(StandardCharsets.UTF_8));

        ThreadGuardedFileStore store = new ThreadGuardedFileStore();
        store.forbidCurrentThread();
        ManualWorker worker = new ManualWorker();
        ManualMain main = new ManualMain();

        FeedbackSync sync = new FeedbackSync(noBackup, store, worker, main, msg -> { }, () -> 100_000L);
        assertFalse("Not yet hydrated", sync.enabled());

        // Clear choice for tt100 arrives BEFORE hydration finishes — must not be dropped.
        sync.choice(new JSONObject().put("id", "tt100").put("type", "movie").put("decision", RecommendationTaste.MORE));
        worker.drainOnBackgroundThread();
        main.drain();

        assertTrue(sync.enabled());
        JSONObject afterChoice = new JSONObject(new String(Files.readAllBytes(outbox.toPath()), StandardCharsets.UTF_8));
        assertEquals(0, afterChoice.getJSONObject("pending").length());
        sync.close();

        // Now verify disable() before hydration wins over disk enabled=true.
        Files.write(outbox.toPath(), initial.toString().getBytes(StandardCharsets.UTF_8));
        ManualWorker worker2 = new ManualWorker();
        ManualMain main2 = new ManualMain();
        FeedbackSync sync2 = new FeedbackSync(noBackup, store, worker2, main2, msg -> { }, () -> 100_000L);
        sync2.disable();
        worker2.drainOnBackgroundThread();
        main2.drain();

        assertFalse(sync2.enabled());
        JSONObject afterDisable = new JSONObject(new String(Files.readAllBytes(outbox.toPath()), StandardCharsets.UTF_8));
        assertFalse(afterDisable.getBoolean("enabled"));
        assertEquals(0, afterDisable.getJSONObject("pending").length());
        sync2.close();
    }
}
