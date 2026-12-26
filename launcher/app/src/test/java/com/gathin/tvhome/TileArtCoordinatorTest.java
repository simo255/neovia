package com.gathin.tvhome;

import android.content.ComponentCallbacks2;

import org.junit.Test;

import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM tests for {@link TileArtCoordinator} and {@link TileArtCache}: reload retention,
 * package update eviction, memory-trim cancellation, stale callback rejection, and shutdown.
 */
public class TileArtCoordinatorTest {

    /** Single-thread executor with manual UI-queue flushing so tests control callback timing deterministically. */
    private static final class TestHarness {
        final ExecutorService worker = Executors.newSingleThreadExecutor();
        final Queue<Runnable> uiQueue = new ArrayDeque<>();
        final TileArtCoordinator<String> coordinator = new TileArtCoordinator<>(worker, r -> {
            synchronized (uiQueue) {
                uiQueue.add(r);
            }
        });

        void awaitWorkerIdle() throws Exception {
            worker.submit(() -> { }).get(5, TimeUnit.SECONDS);
        }

        void drainUi() {
            while (true) {
                Runnable next;
                synchronized (uiQueue) {
                    next = uiQueue.poll();
                }
                if (next == null) break;
                next.run();
            }
        }

        void close() {
            coordinator.shutdown();
        }
    }

    @Test
    public void reloadRetainsUnchangedPackagesAndEvictsUpdatedOrRemovedPackages() throws Exception {
        TestHarness h = new TestHarness();
        try {
            // Populate cache for 3 packages
            h.coordinator.requestAmbient("com.unchanged/.Main", 100L, s -> 0xFF112233, c -> { });
            h.coordinator.requestBackdrop("com.unchanged/.Main", 100L,
                    s -> new TileColorMath.BackdropResult(new int[]{0xFF111111, 0xFF222222}, 0), r -> { });
            h.coordinator.requestHeroArt("com.unchanged/.Main", 100L, s -> "hero-unchanged", b -> { });

            h.coordinator.requestAmbient("com.updated/.Main", 200L, s -> 0xFF445566, c -> { });
            h.coordinator.requestHeroArt("com.updated/.Main", 200L, s -> "hero-old", b -> { });

            h.coordinator.requestAmbient("com.removed/.Main", 300L, s -> 0xFF778899, c -> { });
            h.awaitWorkerIdle();
            h.drainUi();

            assertEquals(3, h.coordinator.cacheSize());

            // Simulate reload: com.unchanged kept, com.updated has newer lastUpdateTime, com.removed gone
            Map<String, Long> versions = new HashMap<>();
            versions.put("com.unchanged/.Main", 100L);
            versions.put("com.updated/.Main", 250L);
            h.coordinator.onReload(versions);

            assertEquals(1, h.coordinator.cacheSize());
            assertEquals(0xFF112233, h.coordinator.getCachedAmbient("com.unchanged/.Main", 100L));
            assertArrayEquals(new int[]{0xFF111111, 0xFF222222},
                    h.coordinator.getCachedBackdrop("com.unchanged/.Main", 100L));
            assertEquals("hero-unchanged", h.coordinator.getCachedHeroArt("com.unchanged/.Main", 100L));
            assertTrue(h.coordinator.hasCachedHeroArt("com.unchanged/.Main"));

            assertEquals(0, h.coordinator.getCachedAmbient("com.updated/.Main", 250L));
            assertNull(h.coordinator.getCachedHeroArt("com.updated/.Main", 250L));
            assertFalse(h.coordinator.hasCachedHeroArt("com.updated/.Main"));
            assertEquals(0, h.coordinator.getCachedAmbient("com.removed/.Main", 300L));
        } finally {
            h.close();
        }
    }

    @Test
    public void staleCallbacksFromOlderGenerationAreIgnored() throws Exception {
        TestHarness h = new TestHarness();
        try {
            AtomicInteger ambientUpdates = new AtomicInteger();
            AtomicInteger backdropUpdates = new AtomicInteger();
            AtomicInteger heroUpdates = new AtomicInteger();

            h.coordinator.requestAmbient("com.app/.A", 10L, s -> 0xFFAA0000, c -> ambientUpdates.incrementAndGet());
            h.coordinator.requestBackdrop("com.app/.A", 10L,
                    s -> new TileColorMath.BackdropResult(new int[]{0xFF101010, 0xFF202020}, 0),
                    r -> backdropUpdates.incrementAndGet());
            h.coordinator.requestHeroArt("com.app/.A", 10L, s -> "stale-hero", b -> heroUpdates.incrementAndGet());

            // Let worker finish and enqueue UI callbacks, then reload BEFORE UI drains them
            h.awaitWorkerIdle();
            Map<String, Long> next = new HashMap<>();
            next.put("com.app/.A", 10L);
            h.coordinator.onReload(next);

            // Draining UI callbacks from generation 0 must be completely ignored
            h.drainUi();
            assertEquals(0, ambientUpdates.get());
            assertEquals(0, backdropUpdates.get());
            assertEquals(0, heroUpdates.get());
            assertEquals(0, h.coordinator.getCachedAmbient("com.app/.A", 10L));
        } finally {
            h.close();
        }
    }

    @Test
    public void recycledHolderAndSupersededFocusGuardsIgnoreStaleResults() throws Exception {
        TestHarness h = new TestHarness();
        try {
            // Simulate RecyclerView holder rebound from tile A -> tile B before A's worker finishes
            AtomicReference<String> holderBoundKey = new AtomicReference<>("com.app/.A");
            AtomicReference<int[]> holderBg = new AtomicReference<>(null);
            h.coordinator.requestBackdrop("com.app/.A", 1L,
                    s -> new TileColorMath.BackdropResult(new int[]{0xFF111111, 0xFF222222}, 0),
                    res -> {
                        if ("com.app/.A".equals(holderBoundKey.get())) {
                            holderBg.set(res.backdrop);
                        }
                    });

            // Simulate D-pad focus moving from dock tile A -> dock tile B before A's worker finishes
            AtomicReference<String> focusedKey = new AtomicReference<>("com.app/.A");
            AtomicInteger activeGlow = new AtomicInteger(0xFF444444);
            AtomicReference<String> activeHeroArt = new AtomicReference<>("initial");

            h.coordinator.requestAmbient("com.app/.A", 1L, s -> 0xFFFF0000, color -> {
                if ("com.app/.A".equals(focusedKey.get())) activeGlow.set(color);
            });
            h.coordinator.requestHeroArt("com.app/.A", 1L, s -> "hero-A", art -> {
                if ("com.app/.A".equals(focusedKey.get())) activeHeroArt.set(art);
            });

            // Holder recycled to B and focus moved to B before UI drains A's callbacks
            holderBoundKey.set("com.app/.B");
            focusedKey.set("com.app/.B");

            h.awaitWorkerIdle();
            h.drainUi();

            assertNull("recycled holder must not receive A's backdrop", holderBg.get());
            assertEquals("superseded focus must not overwrite active glow", 0xFF444444, activeGlow.get());
            assertEquals("superseded focus must not overwrite active hero art", "initial", activeHeroArt.get());
            // Result is still cached for A so returning to A is an instant hit
            assertEquals(0xFFFF0000, h.coordinator.getCachedAmbient("com.app/.A", 1L));
            assertEquals("hero-A", h.coordinator.getCachedHeroArt("com.app/.A", 1L));
        } finally {
            h.close();
        }
    }

    @Test
    public void trimMemoryCancelsQueuedTasksAndClearsCacheOnlyWhenPolicyReleases() throws Exception {
        LinkedBlockingQueue<Runnable> workQueue = new LinkedBlockingQueue<>();
        ThreadPoolExecutor worker = new ThreadPoolExecutor(1, 1, 0L, TimeUnit.MILLISECONDS, workQueue);
        Queue<Runnable> uiQueue = new ArrayDeque<>();
        TileArtCoordinator<String> coordinator = new TileArtCoordinator<>(worker, r -> {
            synchronized (uiQueue) {
                uiQueue.add(r);
            }
        });
        try {
            // Populate cache with one entry
            coordinator.requestHeroArt("com.keep/.Main", 1L, s -> "hero-bitmap", b -> { });
            worker.submit(() -> { }).get(5, TimeUnit.SECONDS);
            while (!uiQueue.isEmpty()) uiQueue.poll().run();
            assertEquals(1, coordinator.cacheSize());

            // Home is visible (started == true): policy says DO NOT release
            assertFalse(MemoryTrimPolicy.shouldRelease(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, true));
            if (MemoryTrimPolicy.shouldRelease(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW, true)) {
                coordinator.cancelAndClear();
            }
            assertEquals(1, coordinator.cacheSize());

            // Block the single worker thread so subsequent tasks remain queued
            java.util.concurrent.CountDownLatch blocker = new java.util.concurrent.CountDownLatch(1);
            java.util.concurrent.CountDownLatch started = new java.util.concurrent.CountDownLatch(1);
            Future<?> blockingFuture = worker.submit(() -> {
                started.countDown();
                try {
                    blocker.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException ignored) {
                }
            });
            assertTrue(started.await(5, TimeUnit.SECONDS));

            AtomicInteger queuedExecuted = new AtomicInteger();
            coordinator.requestHeroArt("com.queued/.Main", 1L, s -> {
                queuedExecuted.incrementAndGet();
                return "should-not-run";
            }, b -> { });

            // Home is stopped under background pressure: policy says release!
            assertTrue(MemoryTrimPolicy.shouldRelease(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND, false));
            if (MemoryTrimPolicy.shouldRelease(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND, false)) {
                coordinator.cancelAndClear();
            }
            blocker.countDown();
            blockingFuture.get(5, TimeUnit.SECONDS);
            worker.submit(() -> { }).get(5, TimeUnit.SECONDS);

            assertEquals("cache must be cleared on trimMemory", 0, coordinator.cacheSize());
            assertEquals("queued worker task must be cancelled", 0, queuedExecuted.get());
        } finally {
            coordinator.shutdown();
        }
    }

    @Test
    public void shutdownTerminatesExecutorService() {
        ExecutorService worker = Executors.newSingleThreadExecutor();
        TileArtCoordinator<String> coordinator = new TileArtCoordinator<>(worker, Runnable::run);
        coordinator.shutdown();
        assertTrue(worker.isShutdown());
        assertEquals(0, coordinator.cacheSize());
    }

    @Test
    public void duplicateInFlightRequestsCoalesceIntoOneWorkerExecution() throws Exception {
        TestHarness h = new TestHarness();
        try {
            AtomicInteger executions = new AtomicInteger();
            AtomicInteger callbacks = new AtomicInteger();
            h.coordinator.requestAmbient("com.dup/.Main", 5L, s -> {
                executions.incrementAndGet();
                return 0xFF00AAFF;
            }, c -> callbacks.incrementAndGet());
            h.coordinator.requestAmbient("com.dup/.Main", 5L, s -> {
                executions.incrementAndGet();
                return 0xFF00AAFF;
            }, c -> callbacks.incrementAndGet());

            h.awaitWorkerIdle();
            h.drainUi();

            assertEquals("same key in-flight should only compute once", 1, executions.get());
            assertEquals("both callers should receive the result", 2, callbacks.get());
        } finally {
            h.close();
        }
    }
}
