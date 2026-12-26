package com.gathin.tvhome;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class NuvioSyncCoordinatorTest {

    private static NuvioSession.Token validToken(String access, String refresh, long expiresAt) {
        return new NuvioSession.Token(access, refresh, expiresAt, "user-1");
    }

    private static NuvioSyncCoordinator.Clock fixedClock(AtomicLong nowMs) {
        return new NuvioSyncCoordinator.Clock() {
            @Override public long nowMs() { return nowMs.get(); }
            @Override public LocalDate today() { return LocalDate.of(2026, 6, 1); }
        };
    }

    private static JSONArray eightProgressMovies(long now) throws Exception {
        JSONArray rows = new JSONArray();
        for (int i = 1; i <= 8; i++) {
            rows.put(new JSONObject()
                    .put("content_id", String.format("tt000000%d", i))
                    .put("content_type", "movie")
                    .put("position", 600_000L)
                    .put("duration", 3_600_000L)
                    .put("last_watched", now - i * 1000L));
        }
        return rows;
    }

    private static JSONArray sampleLibrary() throws Exception {
        return new JSONArray()
                .put(new JSONObject()
                        .put("content_id", "tt1111111")
                        .put("content_type", "movie")
                        .put("name", "Library Movie")
                        .put("poster", "https://example.com/m.jpg")
                        .put("added_at", 1000L))
                .put(new JSONObject()
                        .put("content_id", "tt2222222")
                        .put("content_type", "series")
                        .put("name", "Library Show")
                        .put("poster", "https://example.com/s.jpg")
                        .put("added_at", 2000L));
    }

    private static JSONArray sampleAddons() throws Exception {
        return new JSONArray()
                .put(new JSONObject()
                        .put("enabled", true)
                        .put("url", "https://addon.example.com/manifest.json"));
    }

    @Test
    public void parallelSyncCompletesUnder550MsWithFourSupabaseAndEightCinemetaCalls() throws Exception {
        AtomicLong now = new AtomicLong(1_700_000_000_000L);
        AtomicInteger metaCalls = new AtomicInteger();

        NuvioSyncCoordinator.Api api = new NuvioSyncCoordinator.Api() {
            @Override public JSONObject refreshToken(String refreshToken) { throw new AssertionError("Unexpected refresh"); }
            @Override public String syncOwner(String accessToken) throws Exception {
                Thread.sleep(75);
                return "owner-1";
            }
            @Override public JSONArray watchProgress(String accessToken, int profileId) throws Exception {
                Thread.sleep(150);
                return eightProgressMovies(now.get());
            }
            @Override public JSONArray watchedItems(String accessToken, int profileId) throws Exception {
                Thread.sleep(150);
                return new JSONArray();
            }
            @Override public JSONArray library(String accessToken, int profileId) throws Exception {
                Thread.sleep(150);
                return new JSONArray();
            }
            @Override public JSONArray addons(String accessToken, String ownerId, int profileId) throws Exception {
                Thread.sleep(75);
                return sampleAddons();
            }
            @Override public JSONObject meta(String type, String id) throws Exception {
                metaCalls.incrementAndGet();
                Thread.sleep(150);
                return new JSONObject().put("id", id).put("name", "Title " + id).put("poster", "https://example.com/" + id + ".jpg");
            }
        };

        NuvioSyncCoordinator coordinator = new NuvioSyncCoordinator(api, fixedClock(now));
        try {
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<NuvioSyncCoordinator.Stage3Result> stage3Ref = new AtomicReference<>();
            AtomicReference<Exception> failureRef = new AtomicReference<>();

            long startNanos = System.nanoTime();
            coordinator.startSync(validToken("acc-1", "ref-1", now.get() + 3_600_000L), "fp-1",
                    new JSONObject(), Collections.emptyList(), new NuvioSyncCoordinator.Sink() {
                        @Override public void persistToken(int expected, NuvioSession.Token next) { }
                        @Override public void onStage2(int expected, NuvioSyncCoordinator.Stage2Result result) { }
                        @Override public void onStage3(int expected, NuvioSyncCoordinator.Stage3Result result) {
                            stage3Ref.set(result);
                            done.countDown();
                        }
                        @Override public void onFailure(int expected, Exception failure) {
                            failureRef.set(failure);
                            done.countDown();
                        }
                    });

            assertTrue("Sync timed out", done.await(3, TimeUnit.SECONDS));
            long elapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);
            assertNull("Unexpected failure: " + failureRef.get(), failureRef.get());
            assertNotNull(stage3Ref.get());
            assertEquals(8, metaCalls.get());
            assertEquals(8, stage3Ref.get().watching.size());
            assertTrue("Expected parallel sync under 550ms (sequential would be ~1800ms), got " + elapsedMs + "ms",
                    elapsedMs < 550L);
        } finally {
            coordinator.close();
        }
    }

    @Test
    public void libraryAndAddonsPublishBeforeMetadataLookupsComplete() throws Exception {
        AtomicLong now = new AtomicLong(1_700_000_000_000L);
        CountDownLatch stage2Fired = new CountDownLatch(1);
        CountDownLatch releaseMeta = new CountDownLatch(1);
        CountDownLatch stage3Fired = new CountDownLatch(1);

        NuvioSyncCoordinator.Api api = new NuvioSyncCoordinator.Api() {
            @Override public JSONObject refreshToken(String refreshToken) { throw new AssertionError("Unexpected refresh"); }
            @Override public String syncOwner(String accessToken) { return "owner-1"; }
            @Override public JSONArray watchProgress(String accessToken, int profileId) throws Exception {
                return new JSONArray().put(new JSONObject()
                        .put("content_id", "tt0000099")
                        .put("content_type", "movie")
                        .put("position", 500_000L)
                        .put("duration", 3_000_000L)
                        .put("last_watched", now.get() - 1000L));
            }
            @Override public JSONArray watchedItems(String accessToken, int profileId) throws Exception {
                return new JSONArray().put(new JSONObject()
                        .put("content_id", "tt0000055")
                        .put("content_type", "movie"));
            }
            @Override public JSONArray library(String accessToken, int profileId) throws Exception {
                return sampleLibrary();
            }
            @Override public JSONArray addons(String accessToken, String ownerId, int profileId) throws Exception {
                return sampleAddons();
            }
            @Override public JSONObject meta(String type, String id) throws Exception {
                assertTrue("Meta lookup should wait for release", releaseMeta.await(2, TimeUnit.SECONDS));
                return new JSONObject().put("id", id).put("name", "Continue Movie").put("poster", "https://example.com/c.jpg");
            }
        };

        NuvioSyncCoordinator coordinator = new NuvioSyncCoordinator(api, fixedClock(now));
        try {
            AtomicReference<NuvioSyncCoordinator.Stage2Result> stage2Ref = new AtomicReference<>();
            AtomicReference<NuvioSyncCoordinator.Stage3Result> stage3Ref = new AtomicReference<>();

            coordinator.startSync(validToken("acc-1", "ref-1", now.get() + 3_600_000L), "fp-1",
                    new JSONObject(), Collections.emptyList(), new NuvioSyncCoordinator.Sink() {
                        @Override public void persistToken(int expected, NuvioSession.Token next) { }
                        @Override public void onStage2(int expected, NuvioSyncCoordinator.Stage2Result result) {
                            stage2Ref.set(result);
                            stage2Fired.countDown();
                        }
                        @Override public void onStage3(int expected, NuvioSyncCoordinator.Stage3Result result) {
                            stage3Ref.set(result);
                            stage3Fired.countDown();
                        }
                        @Override public void onFailure(int expected, Exception failure) {
                            fail("Unexpected failure: " + failure);
                        }
                    });

            assertTrue("Stage 2 must publish while Stage 3 metadata is still blocked",
                    stage2Fired.await(2, TimeUnit.SECONDS));
            assertEquals("Stage 3 should not have completed yet", 1, stage3Fired.getCount());
            assertNotNull(stage2Ref.get());
            assertEquals(1, stage2Ref.get().libraryMovies.size());
            assertEquals(1, stage2Ref.get().libraryShows.size());
            assertEquals(Collections.singletonList("https://addon.example.com/"), stage2Ref.get().addonBases);
            assertTrue(stage2Ref.get().addonsChanged);
            assertTrue(stage2Ref.get().moviesChanged);

            releaseMeta.countDown();
            assertTrue("Stage 3 should finish after metadata is released",
                    stage3Fired.await(2, TimeUnit.SECONDS));
            assertNotNull(stage3Ref.get());
            assertEquals(1, stage3Ref.get().watching.size());
        } finally {
            coordinator.close();
        }
    }

    @Test
    public void fourSimultaneous401sTriggerExactlyOneTokenRefreshAndSucceed() throws Exception {
        AtomicLong now = new AtomicLong(1_700_000_000_000L);
        CyclicBarrier fourWay401 = new CyclicBarrier(4);
        AtomicInteger refreshCalls = new AtomicInteger();
        AtomicInteger persistCalls = new AtomicInteger();

        NuvioSyncCoordinator.Api api = new NuvioSyncCoordinator.Api() {
            private void requireFresh(String accessToken) throws Exception {
                if ("acc-expired".equals(accessToken)) {
                    fourWay401.await(2, TimeUnit.SECONDS);
                    throw new NuvioApi.Failure(401, "JWT expired");
                }
                assertEquals("acc-fresh", accessToken);
            }

            @Override public JSONObject refreshToken(String refreshToken) throws Exception {
                refreshCalls.incrementAndGet();
                Thread.sleep(40);
                return new JSONObject()
                        .put("access_token", "acc-fresh")
                        .put("refresh_token", "ref-fresh")
                        .put("expires_in", 3600L)
                        .put("user_id", "user-1");
            }
            @Override public String syncOwner(String accessToken) throws Exception {
                requireFresh(accessToken);
                return "owner-1";
            }
            @Override public JSONArray watchProgress(String accessToken, int profileId) throws Exception {
                requireFresh(accessToken);
                return new JSONArray();
            }
            @Override public JSONArray watchedItems(String accessToken, int profileId) throws Exception {
                requireFresh(accessToken);
                return new JSONArray();
            }
            @Override public JSONArray library(String accessToken, int profileId) throws Exception {
                requireFresh(accessToken);
                return sampleLibrary();
            }
            @Override public JSONArray addons(String accessToken, String ownerId, int profileId) throws Exception {
                requireFresh(accessToken);
                return sampleAddons();
            }
            @Override public JSONObject meta(String type, String id) { return null; }
        };

        NuvioSyncCoordinator coordinator = new NuvioSyncCoordinator(api, fixedClock(now));
        try {
            CountDownLatch done = new CountDownLatch(1);
            AtomicReference<Exception> failureRef = new AtomicReference<>();
            AtomicReference<NuvioSyncCoordinator.Stage3Result> stage3Ref = new AtomicReference<>();
            int expectedGen = coordinator.generation();

            coordinator.startSync(validToken("acc-expired", "ref-1", now.get() + 3_600_000L), "fp-1",
                    new JSONObject(), Collections.emptyList(), new NuvioSyncCoordinator.Sink() {
                        @Override public void persistToken(int expected, NuvioSession.Token next) {
                            assertEquals(expectedGen, expected);
                            assertEquals("acc-fresh", next.accessToken);
                            persistCalls.incrementAndGet();
                        }
                        @Override public void onStage2(int expected, NuvioSyncCoordinator.Stage2Result result) { }
                        @Override public void onStage3(int expected, NuvioSyncCoordinator.Stage3Result result) {
                            stage3Ref.set(result);
                            done.countDown();
                        }
                        @Override public void onFailure(int expected, Exception failure) {
                            failureRef.set(failure);
                            done.countDown();
                        }
                    });

            assertTrue("Sync timed out", done.await(3, TimeUnit.SECONDS));
            assertNull("Unexpected failure: " + failureRef.get(), failureRef.get());
            assertNotNull(stage3Ref.get());
            assertEquals("Expected single-flight refreshToken() call", 1, refreshCalls.get());
            assertEquals("Expected single persistToken() call", 1, persistCalls.get());
            assertEquals("acc-fresh", stage3Ref.get().token.accessToken);
        } finally {
            coordinator.close();
        }
    }

    @Test
    public void syncOwnerIsCachedPerFingerprintAndClearedOnDisconnectOrAccountSwitch() throws Exception {
        AtomicLong now = new AtomicLong(1_700_000_000_000L);
        AtomicInteger syncOwnerCalls = new AtomicInteger();
        AtomicInteger addonsCalls = new AtomicInteger();

        NuvioSyncCoordinator.Api api = new NuvioSyncCoordinator.Api() {
            @Override public JSONObject refreshToken(String refreshToken) { throw new AssertionError(); }
            @Override public String syncOwner(String accessToken) {
                return "owner-" + syncOwnerCalls.incrementAndGet();
            }
            @Override public JSONArray watchProgress(String accessToken, int profileId) { return new JSONArray(); }
            @Override public JSONArray watchedItems(String accessToken, int profileId) { return new JSONArray(); }
            @Override public JSONArray library(String accessToken, int profileId) { return new JSONArray(); }
            @Override public JSONArray addons(String accessToken, String ownerId, int profileId) throws Exception {
                addonsCalls.incrementAndGet();
                return sampleAddons();
            }
            @Override public JSONObject meta(String type, String id) { return null; }
        };

        NuvioSyncCoordinator coordinator = new NuvioSyncCoordinator(api, fixedClock(now));
        try {
            NuvioSession.Token token = validToken("acc-1", "ref-1", now.get() + 3_600_000L);

            runSyncAndWait(coordinator, token, "fp-A", Collections.emptyList());
            assertEquals(1, syncOwnerCalls.get());
            assertEquals(1, addonsCalls.get());

            // Second sync on same fingerprint skips syncOwner()
            runSyncAndWait(coordinator, token, "fp-A", Collections.emptyList());
            assertEquals(1, syncOwnerCalls.get());
            assertEquals(2, addonsCalls.get());

            // Disconnect clears cached syncOwner
            coordinator.cancelAndClearAccount();
            runSyncAndWait(coordinator, token, "fp-A", Collections.emptyList());
            assertEquals(2, syncOwnerCalls.get());
            assertEquals(3, addonsCalls.get());

            // Different fingerprint misses cache and fetches fresh syncOwner
            runSyncAndWait(coordinator, token, "fp-B", Collections.emptyList());
            assertEquals(3, syncOwnerCalls.get());
            assertEquals(4, addonsCalls.get());
        } finally {
            coordinator.close();
        }
    }

    @Test
    public void addonFetchErrorIsIsolatedAndPreservesPreviousAddons() throws Exception {
        AtomicLong now = new AtomicLong(1_700_000_000_000L);
        NuvioSyncCoordinator.Api api = new NuvioSyncCoordinator.Api() {
            @Override public JSONObject refreshToken(String refreshToken) { throw new AssertionError(); }
            @Override public String syncOwner(String accessToken) throws Exception {
                throw new NuvioApi.Failure(500, "addon backend down");
            }
            @Override public JSONArray watchProgress(String accessToken, int profileId) { return new JSONArray(); }
            @Override public JSONArray watchedItems(String accessToken, int profileId) { return new JSONArray(); }
            @Override public JSONArray library(String accessToken, int profileId) throws Exception { return sampleLibrary(); }
            @Override public JSONArray addons(String accessToken, String ownerId, int profileId) { throw new AssertionError(); }
            @Override public JSONObject meta(String type, String id) { return null; }
        };

        NuvioSyncCoordinator coordinator = new NuvioSyncCoordinator(api, fixedClock(now));
        try {
            List<String> existingAddons = Arrays.asList("https://existing.example.com/");
            AtomicReference<NuvioSyncCoordinator.Stage2Result> stage2Ref = new AtomicReference<>();
            CountDownLatch done = new CountDownLatch(1);

            coordinator.startSync(validToken("acc-1", "ref-1", now.get() + 3_600_000L), "fp-1",
                    new JSONObject(), existingAddons, new NuvioSyncCoordinator.Sink() {
                        @Override public void persistToken(int expected, NuvioSession.Token next) { }
                        @Override public void onStage2(int expected, NuvioSyncCoordinator.Stage2Result result) {
                            stage2Ref.set(result);
                        }
                        @Override public void onStage3(int expected, NuvioSyncCoordinator.Stage3Result result) {
                            done.countDown();
                        }
                        @Override public void onFailure(int expected, Exception failure) {
                            fail("Addon error must not fail sync: " + failure);
                        }
                    });

            assertTrue(done.await(2, TimeUnit.SECONDS));
            assertNotNull(stage2Ref.get());
            assertEquals(existingAddons, stage2Ref.get().addonBases);
            assertFalse(stage2Ref.get().addonsChanged);
            assertEquals(1, stage2Ref.get().libraryMovies.size());
        } finally {
            coordinator.close();
        }
    }

    @Test
    public void disconnectAndCloseInterruptInFlightTasksAndBlockCallbacks() throws Exception {
        verifyCancellationBlocksCallbacks(false);
        verifyCancellationBlocksCallbacks(true);
    }

    private void verifyCancellationBlocksCallbacks(boolean useClose) throws Exception {
        AtomicLong now = new AtomicLong(1_700_000_000_000L);
        CountDownLatch started = new CountDownLatch(4);
        CountDownLatch interrupted = new CountDownLatch(1);
        AtomicInteger callbackCount = new AtomicInteger();

        NuvioSyncCoordinator.Api api = new NuvioSyncCoordinator.Api() {
            private void blockUntilInterrupted() throws InterruptedException {
                started.countDown();
                try {
                    Thread.sleep(5_000);
                } catch (InterruptedException e) {
                    interrupted.countDown();
                    throw e;
                }
            }
            @Override public JSONObject refreshToken(String refreshToken) { throw new AssertionError(); }
            @Override public String syncOwner(String accessToken) throws Exception { blockUntilInterrupted(); return "owner"; }
            @Override public JSONArray watchProgress(String accessToken, int profileId) throws Exception { blockUntilInterrupted(); return new JSONArray(); }
            @Override public JSONArray watchedItems(String accessToken, int profileId) throws Exception { blockUntilInterrupted(); return new JSONArray(); }
            @Override public JSONArray library(String accessToken, int profileId) throws Exception { blockUntilInterrupted(); return new JSONArray(); }
            @Override public JSONArray addons(String accessToken, String ownerId, int profileId) { return new JSONArray(); }
            @Override public JSONObject meta(String type, String id) { return null; }
        };

        NuvioSyncCoordinator coordinator = new NuvioSyncCoordinator(api, fixedClock(now));
        try {
            Future<?> parent = coordinator.startSync(validToken("acc-1", "ref-1", now.get() + 3_600_000L), "fp-1",
                    new JSONObject(), Collections.emptyList(), new NuvioSyncCoordinator.Sink() {
                        @Override public void persistToken(int expected, NuvioSession.Token next) { callbackCount.incrementAndGet(); }
                        @Override public void onStage2(int expected, NuvioSyncCoordinator.Stage2Result result) { callbackCount.incrementAndGet(); }
                        @Override public void onStage3(int expected, NuvioSyncCoordinator.Stage3Result result) { callbackCount.incrementAndGet(); }
                        @Override public void onFailure(int expected, Exception failure) { callbackCount.incrementAndGet(); }
                    });

            assertTrue("Expected all 4 Stage 1 tasks to start in parallel", started.await(2, TimeUnit.SECONDS));
            if (useClose) {
                coordinator.close();
            } else {
                coordinator.cancelAndClearAccount();
            }

            assertTrue("In-flight pool tasks must be interrupted", interrupted.await(2, TimeUnit.SECONDS));
            assertTrue(parent.isCancelled() || parent.isDone());
            Thread.sleep(50);
            assertEquals("No callbacks or cache writes may fire after cancellation", 0, callbackCount.get());
        } finally {
            coordinator.close();
        }
    }

    @Test
    public void metadataCacheHonorsTtlEvictionCapAndStaleFallback() throws Exception {
        AtomicLong now = new AtomicLong(1_700_000_000_000L);
        AtomicInteger metaCalls = new AtomicInteger();
        AtomicReference<Boolean> failMeta = new AtomicReference<>(false);
        AtomicReference<JSONArray> progressSource = new AtomicReference<>(new JSONArray());

        NuvioSyncCoordinator.Api api = new NuvioSyncCoordinator.Api() {
            @Override public JSONObject refreshToken(String refreshToken) { throw new AssertionError(); }
            @Override public String syncOwner(String accessToken) { return "owner-1"; }
            @Override public JSONArray watchProgress(String accessToken, int profileId) { return progressSource.get(); }
            @Override public JSONArray watchedItems(String accessToken, int profileId) { return new JSONArray(); }
            @Override public JSONArray library(String accessToken, int profileId) { return new JSONArray(); }
            @Override public JSONArray addons(String accessToken, String ownerId, int profileId) { return new JSONArray(); }
            @Override public JSONObject meta(String type, String id) throws Exception {
                metaCalls.incrementAndGet();
                if (Boolean.TRUE.equals(failMeta.get())) throw new NuvioApi.Failure(503, "Cinemeta error");
                return new JSONObject().put("id", id).put("name", "Meta " + id).put("poster", "https://example.com/" + id + ".jpg");
            }
        };

        NuvioSyncCoordinator coordinator = new NuvioSyncCoordinator(api, fixedClock(now));
        try {
            NuvioSession.Token token = validToken("acc-1", "ref-1", now.get() + 100 * 3_600_000L);

            // Populate 56 distinct titles across 7 waves of 8 to verify 48-entry cap
            for (int wave = 0; wave < 7; wave++) {
                JSONArray batch = new JSONArray();
                for (int i = 0; i < 8; i++) {
                    int num = wave * 8 + i + 1;
                    batch.put(new JSONObject()
                            .put("content_id", String.format("tt%07d", num))
                            .put("content_type", "movie")
                            .put("position", 500_000L)
                            .put("duration", 3_000_000L)
                            .put("last_watched", now.get() - i * 1000L));
                }
                progressSource.set(batch);
                runSyncAndWait(coordinator, token, "fp-1", Collections.emptyList());
            }
            assertEquals(56, metaCalls.get());
            assertEquals(NuvioSyncCoordinator.META_CACHE_MAX, coordinator.metaCacheSize());

            // Fresh hit on the last wave skips Cinemeta
            runSyncAndWait(coordinator, token, "fp-1", Collections.emptyList());
            assertEquals(56, metaCalls.get());

            // Advance past 6-hour TTL and fail Cinemeta: stale cache fallback keeps watching items populated
            now.addAndGet(NuvioSyncCoordinator.META_TTL_MS + 1000L);
            failMeta.set(true);
            NuvioSyncCoordinator.Stage3Result fallbackResult = runSyncAndWait(coordinator, token, "fp-1", Collections.emptyList());
            assertEquals(64, metaCalls.get());
            assertEquals(8, fallbackResult.watching.size());
        } finally {
            coordinator.close();
        }
    }

    private static NuvioSyncCoordinator.Stage3Result runSyncAndWait(NuvioSyncCoordinator coordinator,
            NuvioSession.Token token, String fp, List<String> previousAddons) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<NuvioSyncCoordinator.Stage3Result> resultRef = new AtomicReference<>();
        AtomicReference<Exception> failureRef = new AtomicReference<>();
        coordinator.startSync(token, fp, new JSONObject(), previousAddons, new NuvioSyncCoordinator.Sink() {
            @Override public void persistToken(int expected, NuvioSession.Token next) { }
            @Override public void onStage2(int expected, NuvioSyncCoordinator.Stage2Result result) { }
            @Override public void onStage3(int expected, NuvioSyncCoordinator.Stage3Result result) {
                resultRef.set(result);
                done.countDown();
            }
            @Override public void onFailure(int expected, Exception failure) {
                failureRef.set(failure);
                done.countDown();
            }
        });
        assertTrue("Sync timed out", done.await(3, TimeUnit.SECONDS));
        assertNull("Unexpected failure: " + failureRef.get(), failureRef.get());
        assertNotNull(resultRef.get());
        return resultRef.get();
    }
}
