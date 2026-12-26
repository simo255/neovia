package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.ToIntFunction;

/**
 * Coordinates single-thread background sampling of tile colours and hero art, caching results
 * across reloads and guarding UI-thread callbacks with a reload generation counter.
 */
final class TileArtCoordinator<B> {
    private final ExecutorService executor;
    private final Consumer<Runnable> uiPoster;
    private final TileArtCache<B> cache = new TileArtCache<>();
    /** Owned exclusively by the single worker thread. */
    private final TileColorMath.Scratch scratch = new TileColorMath.Scratch();
    private final List<Future<?>> pending = new ArrayList<>();
    private final Set<String> inFlightBackdrop = new HashSet<>();
    private final Set<String> inFlightAmbient = new HashSet<>();
    private final Set<String> inFlightHeroArt = new HashSet<>();
    private final Map<String, List<Consumer<TileColorMath.BackdropResult>>> backdropListeners = new HashMap<>();
    private final Map<String, List<IntConsumer>> ambientListeners = new HashMap<>();
    private final Map<String, List<Consumer<B>>> heroArtListeners = new HashMap<>();
    private int generation;
    private boolean shutDown;

    TileArtCoordinator(ExecutorService executor, Consumer<Runnable> uiPoster) {
        this.executor = executor;
        this.uiPoster = uiPoster;
    }

    static TileArtCoordinator<Bitmap> createAndroid() {
        ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
            Thread t = new Thread(r, "tvhome-art-sampler");
            t.setDaemon(true);
            t.setPriority(Thread.NORM_PRIORITY - 1);
            return t;
        });
        Handler mainHandler = new Handler(Looper.getMainLooper());
        return new TileArtCoordinator<>(worker, mainHandler::post);
    }

    int generation() {
        return generation;
    }

    int cacheSize() {
        return cache.size();
    }

    int getCachedAmbient(String key, long lastUpdateTime) {
        return cache.getAmbient(key, lastUpdateTime);
    }

    int[] getCachedBackdrop(String key, long lastUpdateTime) {
        return cache.getBackdrop(key, lastUpdateTime);
    }

    B getCachedHeroArt(String key, long lastUpdateTime) {
        return cache.getHeroArt(key, lastUpdateTime);
    }

    boolean hasCachedHeroArt(String key) {
        return cache.hasHeroArt(key);
    }

    void requestBackdrop(String key, long lastUpdateTime,
                         Function<TileColorMath.Scratch, TileColorMath.BackdropResult> work,
                         Consumer<TileColorMath.BackdropResult> onResult) {
        if (shutDown || key == null) return;
        int[] cached = cache.getBackdrop(key, lastUpdateTime);
        if (cached != null) {
            onResult.accept(new TileColorMath.BackdropResult(cached, cache.getAmbient(key, lastUpdateTime)));
            return;
        }
        backdropListeners.computeIfAbsent(key, k -> new ArrayList<>(1)).add(onResult);
        if (!inFlightBackdrop.add(key)) return;
        final int gen = generation;
        try {
            Future<?> future = executor.submit(() -> {
                TileColorMath.BackdropResult result = work.apply(scratch);
                uiPoster.accept(() -> {
                    if (shutDown || gen != generation) return;
                    inFlightBackdrop.remove(key);
                    List<Consumer<TileColorMath.BackdropResult>> listeners = backdropListeners.remove(key);
                    if (result != null) {
                        if (result.backdrop != null) cache.putBackdrop(key, lastUpdateTime, result.backdrop);
                        if (result.computedAmbient != 0) cache.putAmbient(key, lastUpdateTime, result.computedAmbient);
                        if (listeners != null) {
                            for (Consumer<TileColorMath.BackdropResult> listener : listeners) {
                                listener.accept(result);
                            }
                        }
                    }
                });
            });
            trackPending(future);
        } catch (RejectedExecutionException ignored) {
            inFlightBackdrop.remove(key);
            backdropListeners.remove(key);
        }
    }

    void requestAmbient(String key, long lastUpdateTime,
                        ToIntFunction<TileColorMath.Scratch> work,
                        IntConsumer onResult) {
        if (shutDown || key == null) return;
        int cached = cache.getAmbient(key, lastUpdateTime);
        if (cached != 0) {
            onResult.accept(cached);
            return;
        }
        ambientListeners.computeIfAbsent(key, k -> new ArrayList<>(1)).add(onResult);
        if (!inFlightAmbient.add(key)) return;
        final int gen = generation;
        try {
            Future<?> future = executor.submit(() -> {
                int color = work.applyAsInt(scratch);
                uiPoster.accept(() -> {
                    if (shutDown || gen != generation) return;
                    inFlightAmbient.remove(key);
                    List<IntConsumer> listeners = ambientListeners.remove(key);
                    if (color != 0) cache.putAmbient(key, lastUpdateTime, color);
                    if (listeners != null) {
                        for (IntConsumer listener : listeners) {
                            listener.accept(color);
                        }
                    }
                });
            });
            trackPending(future);
        } catch (RejectedExecutionException ignored) {
            inFlightAmbient.remove(key);
            ambientListeners.remove(key);
        }
    }

    void requestHeroArt(String key, long lastUpdateTime,
                        Function<TileColorMath.Scratch, B> work,
                        Consumer<B> onResult) {
        if (shutDown || key == null) return;
        B cached = cache.getHeroArt(key, lastUpdateTime);
        if (cached != null) {
            onResult.accept(cached);
            return;
        }
        heroArtListeners.computeIfAbsent(key, k -> new ArrayList<>(1)).add(onResult);
        if (!inFlightHeroArt.add(key)) return;
        final int gen = generation;
        try {
            Future<?> future = executor.submit(() -> {
                B art = work.apply(scratch);
                uiPoster.accept(() -> {
                    if (shutDown || gen != generation) return;
                    inFlightHeroArt.remove(key);
                    List<Consumer<B>> listeners = heroArtListeners.remove(key);
                    if (art != null) cache.putHeroArt(key, lastUpdateTime, art);
                    if (listeners != null) {
                        for (Consumer<B> listener : listeners) {
                            listener.accept(art);
                        }
                    }
                });
            });
            trackPending(future);
        } catch (RejectedExecutionException ignored) {
            inFlightHeroArt.remove(key);
            heroArtListeners.remove(key);
        }
    }

    /** Retains cached entries for unchanged packages and invalidates in-flight callbacks from before the reload. */
    void onReload(Map<String, Long> currentVersions) {
        generation++;
        cancelPending();
        cache.retain(currentVersions);
    }

    /** Cancels queued worker tasks and releases all cached colours and bitmaps (e.g. under memory pressure). */
    void cancelAndClear() {
        generation++;
        cancelPending();
        cache.clear();
    }

    /** Permanently stops the worker executor when the activity is destroyed. */
    void shutdown() {
        shutDown = true;
        cancelAndClear();
        executor.shutdownNow();
    }

    private void trackPending(Future<?> future) {
        pending.removeIf(Future::isDone);
        pending.add(future);
    }

    private void cancelPending() {
        for (Future<?> f : pending) f.cancel(false);
        pending.clear();
        inFlightBackdrop.clear();
        inFlightAmbient.clear();
        inFlightHeroArt.clear();
        backdropListeners.clear();
        ambientListeners.clear();
        heroArtListeners.clear();
    }
}
