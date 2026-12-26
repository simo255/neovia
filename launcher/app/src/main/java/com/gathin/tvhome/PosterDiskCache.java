package com.gathin.tvhome;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.LongSupplier;

/**
 * Pure-Java asynchronous disk cache for poster artwork with an O(1) access-ordered LRU index,
 * atomic sibling temp-file replacement, and bounded backpressure queue.
 */
final class PosterDiskCache {
    static final long MAX_BYTES = 12_000_000L;
    static final long LOW_WATERMARK_BYTES = 9_000_000L;
    static final int DEFAULT_MAX_QUEUED_TASKS = 32;
    private static final String TEMP_SUFFIX = ".tmp";

    interface FileWriter {
        void write(File tempFile, File targetFile, byte[] data) throws IOException;
    }

    private final File dir;
    private final long maxBytes;
    private final long lowWatermarkBytes;
    private final LongSupplier clock;
    private final FileWriter fileWriter;
    private final ThreadPoolExecutor writer;
    private final LinkedHashMap<String, Long> index = new LinkedHashMap<>(16, 0.75f, true);
    private final AtomicLong tempSequence = new AtomicLong();
    private final AtomicLong droppedTasks = new AtomicLong();
    private final AtomicInteger directoryScans = new AtomicInteger();
    private boolean initialized;
    private volatile long totalBytes;
    private volatile boolean closed;

    PosterDiskCache(File dir) {
        this(dir, MAX_BYTES, LOW_WATERMARK_BYTES, DEFAULT_MAX_QUEUED_TASKS,
                System::currentTimeMillis, PosterDiskCache::writeAtomically);
    }

    PosterDiskCache(File dir, long maxBytes, long lowWatermarkBytes, int maxQueuedTasks,
                    LongSupplier clock, FileWriter fileWriter) {
        this.dir = dir;
        this.maxBytes = maxBytes;
        this.lowWatermarkBytes = lowWatermarkBytes;
        this.clock = clock;
        this.fileWriter = fileWriter;
        this.writer = new ThreadPoolExecutor(
                1, 1, 0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(Math.max(1, maxQueuedTasks)),
                runnable -> {
                    Thread thread = new Thread(runnable, "poster-disk-cache");
                    thread.setDaemon(true);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy()
        );
    }

    File fileFor(String key) {
        return new File(dir, key);
    }

    boolean saveAsync(String key, byte[] data) {
        if (!validKey(key) || data == null || data.length == 0 || data.length > PosterData.MAX_BYTES) {
            return false;
        }
        return enqueue(() -> saveInternal(key, data));
    }

    boolean touchAsync(String key) {
        if (!validKey(key)) return false;
        return enqueue(() -> touchInternal(key));
    }

    boolean discardAsync(String key) {
        if (!validKey(key)) return false;
        return enqueue(() -> discardInternal(key));
    }

    void close() {
        closed = true;
        writer.getQueue().clear();
        writer.shutdown();
    }

    long trackedBytes() {
        return totalBytes;
    }

    long droppedTasks() {
        return droppedTasks.get();
    }

    int directoryScans() {
        return directoryScans.get();
    }

    boolean flush(long timeout, TimeUnit unit) throws InterruptedException {
        long deadlineNanos = System.nanoTime() + unit.toNanos(timeout);
        CountDownLatch latch = new CountDownLatch(1);
        while (!closed) {
            try {
                writer.execute(latch::countDown);
                long remaining = deadlineNanos - System.nanoTime();
                return remaining > 0 && latch.await(remaining, TimeUnit.NANOSECONDS);
            } catch (RejectedExecutionException full) {
                if (System.nanoTime() >= deadlineNanos) return false;
                Thread.sleep(1);
            }
        }
        long remaining = deadlineNanos - System.nanoTime();
        return remaining > 0 && writer.awaitTermination(remaining, TimeUnit.NANOSECONDS);
    }

    private boolean enqueue(Runnable task) {
        if (closed) return false;
        try {
            writer.execute(task);
            return true;
        } catch (RejectedExecutionException rejected) {
            droppedTasks.incrementAndGet();
            return false;
        }
    }

    private void ensureInitialized() {
        if (initialized) return;
        initialized = true;
        if (!dir.isDirectory()) {
            dir.mkdirs();
        }
        directoryScans.incrementAndGet();
        File[] files = dir.listFiles();
        if (files == null || files.length == 0) {
            totalBytes = 0L;
            return;
        }
        List<FileEntry> existing = new ArrayList<>(files.length);
        for (File file : files) {
            if (!file.isFile()) continue;
            if (file.getName().endsWith(TEMP_SUFFIX)) {
                file.delete();
                continue;
            }
            existing.add(new FileEntry(file.getName(), file.lastModified(), file.length()));
        }
        existing.sort(Comparator.comparingLong(e -> e.lastModified));
        long bytes = 0L;
        for (FileEntry entry : existing) {
            index.put(entry.name, entry.size);
            bytes += entry.size;
        }
        totalBytes = bytes;
    }

    private void saveInternal(String key, byte[] data) {
        ensureInitialized();
        if (!dir.isDirectory()) {
            dir.mkdirs();
        }
        File target = fileFor(key);
        File temp = new File(dir, key + "." + tempSequence.incrementAndGet() + TEMP_SUFFIX);
        try {
            fileWriter.write(temp, target, data);
            target.setLastModified(clock.getAsLong());
            long size = data.length;
            Long previous = index.put(key, size);
            long updated = totalBytes + size - (previous != null ? previous : 0L);
            totalBytes = Math.max(0L, updated);
            evictIfNeeded();
        } catch (Exception ignored) {
            temp.delete();
        }
    }

    private void touchInternal(String key) {
        ensureInitialized();
        Long size = index.get(key);
        File target = fileFor(key);
        if (size == null) {
            if (!target.isFile()) return;
            long len = target.length();
            index.put(key, len);
            totalBytes += len;
        }
        target.setLastModified(clock.getAsLong());
    }

    private void discardInternal(String key) {
        ensureInitialized();
        fileFor(key).delete();
        Long removed = index.remove(key);
        if (removed != null) {
            totalBytes = Math.max(0L, totalBytes - removed);
        }
    }

    private void evictIfNeeded() {
        if (totalBytes <= maxBytes) return;
        long bytes = totalBytes;
        Iterator<Map.Entry<String, Long>> it = index.entrySet().iterator();
        while (bytes > lowWatermarkBytes && it.hasNext()) {
            Map.Entry<String, Long> oldest = it.next();
            fileFor(oldest.getKey()).delete();
            bytes -= oldest.getValue();
            it.remove();
        }
        totalBytes = Math.max(0L, bytes);
    }

    static void writeAtomically(File tempFile, File targetFile, byte[] data) throws IOException {
        try {
            try (FileOutputStream out = new FileOutputStream(tempFile)) {
                out.write(data);
            }
            try {
                Files.move(tempFile.toPath(), targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (AtomicMoveNotSupportedException fallback) {
                Files.move(tempFile.toPath(), targetFile.toPath(), StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException | RuntimeException failure) {
            tempFile.delete();
            throw failure;
        }
    }

    private static boolean validKey(String key) {
        return key != null && !key.isEmpty() && key.indexOf('/') < 0 && key.indexOf('\\') < 0;
    }

    private static final class FileEntry {
        final String name;
        final long lastModified;
        final long size;

        FileEntry(String name, long lastModified, long size) {
            this.name = name;
            this.lastModified = lastModified;
            this.size = size;
        }
    }
}
