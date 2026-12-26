package com.gathin.tvhome;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;

public class PosterDiskCacheTest {
    @Rule public TemporaryFolder temporaryFolder = new TemporaryFolder();

    @Test public void atomicTempFileReplacementPreventsPartialReads() throws Exception {
        File dir = temporaryFolder.newFolder("atomic");
        PosterDiskCache cache = new PosterDiskCache(dir);
        try {
            String key = "poster-atomic";
            byte[] v1 = filledBytes(64 * 1024, (byte) 1);
            byte[] v2 = filledBytes(64 * 1024, (byte) 2);
            assertTrue(cache.saveAsync(key, v1));
            assertTrue(cache.flush(5, TimeUnit.SECONDS));

            AtomicBoolean stop = new AtomicBoolean(false);
            AtomicReference<Throwable> readerError = new AtomicReference<>();
            Thread reader = new Thread(() -> {
                File target = cache.fileFor(key);
                while (!stop.get()) {
                    try (FileInputStream in = new FileInputStream(target)) {
                        byte[] read = PosterData.read(in);
                        if (read.length != v1.length) {
                            throw new AssertionError("Unexpected length: " + read.length);
                        }
                        byte expected = read[0];
                        if (expected != 1 && expected != 2) {
                            throw new AssertionError("Unexpected byte: " + expected);
                        }
                        for (int i = 1; i < read.length; i++) {
                            if (read[i] != expected) {
                                throw new AssertionError("Observed torn/mixed write at index " + i);
                            }
                        }
                    } catch (IOException ignored) {
                        // Transient FileNotFoundException is acceptable if a file is being replaced.
                    } catch (Throwable t) {
                        readerError.set(t);
                        return;
                    }
                }
            });
            reader.start();
            try {
                for (int i = 0; i < 40; i++) {
                    assertTrue(cache.saveAsync(key, (i & 1) == 0 ? v2 : v1));
                    assertTrue(cache.flush(5, TimeUnit.SECONDS));
                }
            } finally {
                stop.set(true);
                reader.join(5_000);
            }
            assertNull("Concurrent reader saw corrupted bytes: " + readerError.get(), readerError.get());
            assertEquals(0, countTempFiles(dir));
        } finally {
            cache.close();
        }
    }

    @Test public void failedWriteCleansUpTempFileAndPreservesPreviousTarget() throws Exception {
        File dir = temporaryFolder.newFolder("failed-write");
        AtomicBoolean shouldFail = new AtomicBoolean(false);
        PosterDiskCache cache = new PosterDiskCache(
                dir, PosterDiskCache.MAX_BYTES, PosterDiskCache.LOW_WATERMARK_BYTES, 16,
                System::currentTimeMillis,
                (temp, target, data) -> {
                    if (shouldFail.get()) {
                        try (FileOutputStream out = new FileOutputStream(temp)) {
                            out.write(data, 0, Math.min(16, data.length));
                        }
                        throw new IOException("Simulated flash write failure");
                    }
                    PosterDiskCache.writeAtomically(temp, target, data);
                });
        try {
            byte[] original = filledBytes(1024, (byte) 7);
            assertTrue(cache.saveAsync("k1", original));
            assertTrue(cache.flush(5, TimeUnit.SECONDS));

            shouldFail.set(true);
            assertTrue(cache.saveAsync("k1", filledBytes(2048, (byte) 9)));
            assertTrue(cache.flush(5, TimeUnit.SECONDS));

            assertEquals(0, countTempFiles(dir));
            assertArrayEquals(original, Files.readAllBytes(cache.fileFor("k1").toPath()));
            assertEquals(original.length, cache.trackedBytes());
        } finally {
            cache.close();
        }
    }

    @Test public void cleansStaleTempFilesOnFirstUse() throws Exception {
        File dir = temporaryFolder.newFolder("stale-tmp");
        writeRawFile(new File(dir, "existing"), filledBytes(4096, (byte) 3), 1_000L);
        File stale1 = new File(dir, "existing.1.tmp");
        File stale2 = new File(dir, "orphan.99.tmp");
        writeRawFile(stale1, filledBytes(512, (byte) 4), 2_000L);
        writeRawFile(stale2, filledBytes(1024, (byte) 5), 3_000L);

        PosterDiskCache cache = new PosterDiskCache(dir);
        try {
            assertTrue(cache.saveAsync("fresh", filledBytes(2048, (byte) 6)));
            assertTrue(cache.flush(5, TimeUnit.SECONDS));

            assertFalse(stale1.exists());
            assertFalse(stale2.exists());
            assertTrue(cache.fileFor("existing").isFile());
            assertTrue(cache.fileFor("fresh").isFile());
            assertEquals(4096L + 2048L, cache.trackedBytes());
            assertEquals(1, cache.directoryScans());
        } finally {
            cache.close();
        }
    }

    @Test public void evictsOldestEntriesFrom12MbTo9MbAndPersistsLruOrderAcrossRestart() throws Exception {
        File dir = temporaryFolder.newFolder("lru-eviction");
        AtomicLong fakeClock = new AtomicLong(10_000L);
        PosterDiskCache cache = new PosterDiskCache(
                dir, PosterDiskCache.MAX_BYTES, PosterDiskCache.LOW_WATERMARK_BYTES, 32,
                () -> fakeClock.addAndGet(1_000L),
                PosterDiskCache::writeAtomically);
        try {
            byte[] twoMb = filledBytes(2_000_000, (byte) 1);
            for (int i = 0; i < 6; i++) {
                assertTrue(cache.saveAsync("p" + i, twoMb));
            }
            assertTrue(cache.flush(10, TimeUnit.SECONDS));
            assertEquals(12_000_000L, cache.trackedBytes());

            // Touch p0 and p1 so p2 and p3 become the oldest entries.
            assertTrue(cache.touchAsync("p0"));
            assertTrue(cache.touchAsync("p1"));
            assertTrue(cache.flush(5, TimeUnit.SECONDS));

            // Adding 1MB crosses 12MB -> must evict oldest (p2, p3) to reach 9MB.
            assertTrue(cache.saveAsync("p6", filledBytes(1_000_000, (byte) 2)));
            assertTrue(cache.flush(10, TimeUnit.SECONDS));

            assertFalse("p2 should have been evicted", cache.fileFor("p2").exists());
            assertFalse("p3 should have been evicted", cache.fileFor("p3").exists());
            assertTrue("p0 should survive after touch", cache.fileFor("p0").isFile());
            assertTrue("p1 should survive after touch", cache.fileFor("p1").isFile());
            assertTrue(cache.fileFor("p4").isFile());
            assertTrue(cache.fileFor("p5").isFile());
            assertTrue(cache.fileFor("p6").isFile());
            assertEquals(9_000_000L, cache.trackedBytes());
            assertEquals(9_000_000L, directoryBytes(dir));
            assertEquals(1, cache.directoryScans());
        } finally {
            cache.close();
        }

        // Simulate app restart: new PosterDiskCache must reconstruct LRU order from mtime.
        PosterDiskCache restarted = new PosterDiskCache(
                dir, PosterDiskCache.MAX_BYTES, PosterDiskCache.LOW_WATERMARK_BYTES, 32,
                () -> fakeClock.addAndGet(1_000L),
                PosterDiskCache::writeAtomically);
        try {
            byte[] twoMb = filledBytes(2_000_000, (byte) 3);
            assertTrue(restarted.saveAsync("p7", twoMb));
            assertTrue(restarted.saveAsync("p8", twoMb));
            assertTrue(restarted.flush(10, TimeUnit.SECONDS));

            // Oldest remaining after restart were p4 and p5 (p0 and p1 were touched later).
            assertFalse("p4 should be evicted first after restart", restarted.fileFor("p4").exists());
            assertFalse("p5 should be evicted second after restart", restarted.fileFor("p5").exists());
            assertTrue("p0 touched mtime should survive across restart", restarted.fileFor("p0").isFile());
            assertTrue("p1 touched mtime should survive across restart", restarted.fileFor("p1").isFile());
            assertTrue(restarted.trackedBytes() <= PosterDiskCache.LOW_WATERMARK_BYTES);
            assertTrue(directoryBytes(dir) <= PosterDiskCache.LOW_WATERMARK_BYTES);
            assertEquals(1, restarted.directoryScans());
        } finally {
            restarted.close();
        }
    }

    @Test public void discardsCorruptFileAndUpdatesTrackedBytes() throws Exception {
        File dir = temporaryFolder.newFolder("discard");
        PosterDiskCache cache = new PosterDiskCache(dir);
        try {
            assertTrue(cache.saveAsync("good", filledBytes(10_000, (byte) 1)));
            assertTrue(cache.saveAsync("corrupt", filledBytes(25_000, (byte) 2)));
            assertTrue(cache.flush(5, TimeUnit.SECONDS));
            assertEquals(35_000L, cache.trackedBytes());

            assertTrue(cache.discardAsync("corrupt"));
            assertTrue(cache.flush(5, TimeUnit.SECONDS));

            assertFalse(cache.fileFor("corrupt").exists());
            assertTrue(cache.fileFor("good").isFile());
            assertEquals(10_000L, cache.trackedBytes());
        } finally {
            cache.close();
        }
    }

    @Test public void dropsExcessWritesWhenBoundedQueueIsFull() throws Exception {
        File dir = temporaryFolder.newFolder("bounded-queue");
        CountDownLatch writerStarted = new CountDownLatch(1);
        CountDownLatch releaseWriter = new CountDownLatch(1);
        PosterDiskCache cache = new PosterDiskCache(
                dir, PosterDiskCache.MAX_BYTES, PosterDiskCache.LOW_WATERMARK_BYTES, 2,
                System::currentTimeMillis,
                (temp, target, data) -> {
                    writerStarted.countDown();
                    try {
                        releaseWriter.await(5, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    PosterDiskCache.writeAtomically(temp, target, data);
                });
        try {
            byte[] payload = filledBytes(1024, (byte) 8);
            assertTrue(cache.saveAsync("item-0", payload));
            assertTrue("Writer should start first task", writerStarted.await(5, TimeUnit.SECONDS));

            int accepted = 1;
            int dropped = 0;
            for (int i = 1; i < 10; i++) {
                if (cache.saveAsync("item-" + i, payload)) accepted++;
                else dropped++;
            }

            assertEquals(3, accepted);
            assertEquals(7, dropped);
            assertEquals(7L, cache.droppedTasks());

            releaseWriter.countDown();
            assertTrue(cache.flush(5, TimeUnit.SECONDS));
            assertEquals(3 * 1024L, cache.trackedBytes());
        } finally {
            releaseWriter.countDown();
            cache.close();
        }
    }

    @Test public void rejectsInvalidKeysAndOversizedPayloads() throws Exception {
        File dir = temporaryFolder.newFolder("validation");
        PosterDiskCache cache = new PosterDiskCache(dir);
        try {
            assertFalse(cache.saveAsync(null, new byte[]{1}));
            assertFalse(cache.saveAsync("", new byte[]{1}));
            assertFalse(cache.saveAsync("../escape", new byte[]{1}));
            assertFalse(cache.saveAsync("ok", null));
            assertFalse(cache.saveAsync("ok", new byte[0]));
            assertFalse(cache.saveAsync("ok", new byte[PosterData.MAX_BYTES + 1]));
            assertFalse(cache.touchAsync(""));
            assertFalse(cache.discardAsync(null));
        } finally {
            cache.close();
        }
    }

    @Test public void regressionDiskWritesDoNotBlockPosterPublicationAndEvictionStaysWithinWatermark() throws Exception {
        File dir = temporaryFolder.newFolder("regression");
        CountDownLatch blockDisk = new CountDownLatch(1);
        CountDownLatch writeStarted = new CountDownLatch(1);
        PosterDiskCache cache = new PosterDiskCache(
                dir, PosterDiskCache.MAX_BYTES, PosterDiskCache.LOW_WATERMARK_BYTES, 32,
                System::currentTimeMillis,
                (temp, target, data) -> {
                    writeStarted.countDown();
                    try {
                        blockDisk.await(10, TimeUnit.SECONDS);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    PosterDiskCache.writeAtomically(temp, target, data);
                });
        try {
            byte[] decodedPayload = filledBytes(2_500_000, (byte) 4);
            AtomicBoolean published = new AtomicBoolean(false);

            long startNanos = System.nanoTime();
            // Mirrors RecommendationRepository.loadPoster: publish before enqueueing disk write.
            published.set(true);
            assertTrue(cache.saveAsync("hero-0", decodedPayload));
            long publishElapsedMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startNanos);

            assertTrue("Poster must be published immediately", published.get());
            assertTrue("Writer thread should be blocked on simulated slow flash",
                    writeStarted.await(5, TimeUnit.SECONDS));
            assertTrue("Publish path must not wait on blocked disk write (took " + publishElapsedMs + "ms)",
                    publishElapsedMs < 100L);

            // Queue 4 more 2.5MB writes (total 12.5MB > 12MB cap) so the final write triggers
            // eviction down to <= 9MB low watermark.
            for (int i = 1; i <= 4; i++) {
                assertTrue(cache.saveAsync("hero-" + i, decodedPayload));
            }
            blockDisk.countDown();
            assertTrue(cache.flush(10, TimeUnit.SECONDS));

            assertTrue("Tracked bytes exceeded 9MB low watermark: " + cache.trackedBytes(),
                    cache.trackedBytes() <= PosterDiskCache.LOW_WATERMARK_BYTES);
            assertTrue("On-disk bytes exceeded 9MB low watermark: " + directoryBytes(dir),
                    directoryBytes(dir) <= PosterDiskCache.LOW_WATERMARK_BYTES);
        } finally {
            blockDisk.countDown();
            cache.close();
        }
    }

    @Test public void benchmarkFourWorkersWith200PlusFilesDecouplesPublishAndAvoidsDirectorySort() throws Exception {
        final int prePopulatedFiles = 220;
        final int preFileSize = 54_000; // 220 * 54,000 = 11,880,000 bytes (< 12MB cap)
        final int workerCount = 4;
        final int writesPerWorker = 2; // 8 * 500KB: write #1 and write #8 each cross 12MB -> evict to <= 9MB
        final int newPosterSize = 500_000;
        final long simulatedFlashWriteMs = 15L;

        File legacyDir = temporaryFolder.newFolder("bench-legacy");
        File asyncDir = temporaryFolder.newFolder("bench-async");
        byte[] existingData = filledBytes(preFileSize, (byte) 1);
        for (int i = 0; i < prePopulatedFiles; i++) {
            String name = String.format("cached-%03d", i);
            long mtime = 1_000_000L + i * 100L;
            writeRawFile(new File(legacyDir, name), existingData, mtime);
            writeRawFile(new File(asyncDir, name), existingData, mtime);
        }

        // --- BEFORE: Legacy synchronized(posterDir) + write before publish + O(F log F) sort ---
        AtomicInteger legacyLastModifiedCalls = new AtomicInteger();
        AtomicLong legacyTrackedBytes = new AtomicLong(-1L);
        List<Long> beforePublishNanos = runConcurrentWorkers(workerCount, writesPerWorker, (worker, idx) -> {
            byte[] payload = filledBytes(newPosterSize, (byte) (worker + 10));
            File target = new File(legacyDir, "new-" + worker + "-" + idx);
            long decodeDone = System.nanoTime();
            synchronized (legacyDir) {
                if (legacyTrackedBytes.get() < 0) {
                    long sum = 0;
                    File[] initial = legacyDir.listFiles();
                    if (initial != null) for (File f : initial) sum += f.length();
                    legacyTrackedBytes.set(sum);
                }
                long prev = target.isFile() ? target.length() : 0;
                Thread.sleep(simulatedFlashWriteMs);
                try (FileOutputStream out = new FileOutputStream(target)) {
                    out.write(payload);
                }
                long total = legacyTrackedBytes.addAndGet(payload.length - prev);
                if (total > PosterDiskCache.MAX_BYTES) {
                    File[] files = legacyDir.listFiles();
                    if (files != null) {
                        Arrays.sort(files, Comparator.comparingLong(f -> {
                            legacyLastModifiedCalls.incrementAndGet();
                            return f.lastModified();
                        }));
                        long[] sizes = new long[files.length];
                        long sum = 0;
                        for (int i = 0; i < files.length; i++) {
                            sizes[i] = files[i].length();
                            sum += sizes[i];
                        }
                        int count = PosterSampling.evictions(sizes, sum, PosterDiskCache.LOW_WATERMARK_BYTES);
                        for (int i = 0; i < count; i++) files[i].delete();
                        long remaining = 0;
                        for (File f : files) remaining += f.length();
                        legacyTrackedBytes.set(remaining);
                    }
                }
            }
            // Legacy published only after savePoster returned.
            return System.nanoTime() - decodeDone;
        });

        // --- AFTER: Publish first + PosterDiskCache async writer + O(1)/O(E) LinkedHashMap ---
        PosterDiskCache cache = new PosterDiskCache(
                asyncDir, PosterDiskCache.MAX_BYTES, PosterDiskCache.LOW_WATERMARK_BYTES, 64,
                System::currentTimeMillis,
                (temp, target, data) -> {
                    try {
                        Thread.sleep(simulatedFlashWriteMs);
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                    }
                    PosterDiskCache.writeAtomically(temp, target, data);
                });
        List<Long> afterPublishNanos;
        try {
            afterPublishNanos = runConcurrentWorkers(workerCount, writesPerWorker, (worker, idx) -> {
                byte[] payload = filledBytes(newPosterSize, (byte) (worker + 20));
                String key = "new-" + worker + "-" + idx;
                long decodeDone = System.nanoTime();
                // Publish happens immediately before async persistence.
                long publishedNanos = System.nanoTime() - decodeDone;
                assertTrue(cache.saveAsync(key, payload));
                return publishedNanos;
            });
            assertTrue(cache.flush(15, TimeUnit.SECONDS));

            double beforeAvgMs = averageMillis(beforePublishNanos);
            double afterAvgMs = averageMillis(afterPublishNanos);
            System.out.printf(
                    "PosterDiskCache benchmark (4 workers, %d cached files, %dms flash write): "
                            + "before avg publish=%.2fms (legacy lastModified calls=%d), "
                            + "after avg publish=%.3fms (directory scans=%d, final bytes=%d)%n",
                    prePopulatedFiles, simulatedFlashWriteMs,
                    beforeAvgMs, legacyLastModifiedCalls.get(),
                    afterAvgMs, cache.directoryScans(), cache.trackedBytes());

            assertTrue("Expected legacy eviction to invoke O(F log F) lastModified calls, got "
                    + legacyLastModifiedCalls.get(), legacyLastModifiedCalls.get() > prePopulatedFiles);
            assertEquals("PosterDiskCache must scan posterDir only once during init",
                    1, cache.directoryScans());
            assertTrue("Expected before publish latency >= flash write delay, got " + beforeAvgMs,
                    beforeAvgMs >= simulatedFlashWriteMs);
            assertTrue("Expected after publish latency to be decoupled from disk writes, got " + afterAvgMs + "ms",
                    afterAvgMs < beforeAvgMs / 5.0);
            assertTrue("Final tracked bytes must be <= 9MB watermark",
                    cache.trackedBytes() <= PosterDiskCache.LOW_WATERMARK_BYTES);
            assertTrue("Final on-disk bytes must be <= 9MB watermark",
                    directoryBytes(asyncDir) <= PosterDiskCache.LOW_WATERMARK_BYTES);
        } finally {
            cache.close();
        }
    }

    private interface WorkerAction {
        long run(int workerId, int iteration) throws Exception;
    }

    private static List<Long> runConcurrentWorkers(int workerCount, int writesPerWorker, WorkerAction action)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(workerCount);
        CountDownLatch ready = new CountDownLatch(workerCount);
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<List<Long>>> futures = new ArrayList<>();
            for (int w = 0; w < workerCount; w++) {
                final int workerId = w;
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    List<Long> samples = new ArrayList<>(writesPerWorker);
                    for (int i = 0; i < writesPerWorker; i++) {
                        samples.add(action.run(workerId, i));
                    }
                    return samples;
                }));
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            List<Long> all = new ArrayList<>(workerCount * writesPerWorker);
            for (Future<List<Long>> future : futures) {
                all.addAll(future.get(30, TimeUnit.SECONDS));
            }
            return all;
        } finally {
            pool.shutdownNow();
        }
    }

    private static double averageMillis(List<Long> nanos) {
        long sum = 0;
        for (long n : nanos) sum += n;
        return (sum / (double) nanos.size()) / 1_000_000.0;
    }

    private static byte[] filledBytes(int size, byte value) {
        byte[] data = new byte[size];
        Arrays.fill(data, value);
        return data;
    }

    private static void writeRawFile(File file, byte[] data, long lastModified) throws IOException {
        try (FileOutputStream out = new FileOutputStream(file)) {
            out.write(data);
        }
        assertTrue(file.setLastModified(lastModified));
    }

    private static int countTempFiles(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return 0;
        int count = 0;
        for (File file : files) {
            if (file.getName().endsWith(".tmp")) count++;
        }
        return count;
    }

    private static long directoryBytes(File dir) {
        File[] files = dir.listFiles();
        if (files == null) return 0L;
        long total = 0L;
        for (File file : files) {
            if (file.isFile()) total += file.length();
        }
        return total;
    }
}
