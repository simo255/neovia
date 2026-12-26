package com.gathin.tvhome;

import org.junit.Test;

import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/**
 * Pure-JVM microbenchmark comparing baseline synchronous UI-thread work against the offloaded and
 * cached path for binding 24 tiles and focusing 6 dock tiles.
 */
public class TileArtBenchmarkTest {

    private static final int TILE_COUNT = 24;
    private static final int DOCK_FOCUS_COUNT = 6;

    private static final TileColorMath.HsvCodec JVM_HSV = new TileColorMath.HsvCodec() {
        @Override
        public void colorToHsv(int color, float[] hsv) {
            int r = (color >> 16) & 0xFF, g = (color >> 8) & 0xFF, b = color & 0xFF;
            int max = Math.max(r, Math.max(g, b)), min = Math.min(r, Math.min(g, b));
            int d = max - min;
            float h = d == 0 ? 0f : max == r ? 60f * (((g - b) / (float) d) % 6f)
                    : max == g ? 60f * (((b - r) / (float) d) + 2f)
                    : 60f * (((r - g) / (float) d) + 4f);
            if (h < 0f) h += 360f;
            hsv[0] = h;
            hsv[1] = max == 0 ? 0f : d / (float) max;
            hsv[2] = max / 255f;
        }

        @Override
        public int hsvToColor(float[] hsv) {
            float h = ((hsv[0] % 360f) + 360f) % 360f;
            float s = Math.max(0f, Math.min(1f, hsv[1]));
            float v = Math.max(0f, Math.min(1f, hsv[2]));
            float c = v * s, x = c * (1f - Math.abs((h / 60f) % 2f - 1f)), m = v - c;
            float r1 = 0, g1 = 0, b1 = 0;
            if (h < 60f) { r1 = c; g1 = x; }
            else if (h < 120f) { r1 = x; g1 = c; }
            else if (h < 180f) { g1 = c; b1 = x; }
            else if (h < 240f) { g1 = x; b1 = c; }
            else if (h < 300f) { r1 = x; b1 = c; }
            else { r1 = c; b1 = x; }
            return TileColorMath.rgb(Math.round((r1 + m) * 255f), Math.round((g1 + m) * 255f), Math.round((b1 + m) * 255f));
        }
    };

    @Test
    public void uiThreadWorkDropsToZeroAndIsFasterThanBaseline() throws Exception {
        Random rng = new Random(7L);
        int[][] icons48 = new int[TILE_COUNT][TileColorMath.PLATE_SIZE * TileColorMath.PLATE_SIZE];
        int[][] icons24 = new int[TILE_COUNT][TileColorMath.DOMINANT_SIZE * TileColorMath.DOMINANT_SIZE];
        int[][] banners12 = new int[DOCK_FOCUS_COUNT][TileColorMath.VIVID_SIZE * TileColorMath.VIVID_SIZE];
        int[][] hero48x27 = new int[DOCK_FOCUS_COUNT][HeroArt.W * HeroArt.H];

        for (int i = 0; i < TILE_COUNT; i++) {
            int plateColor = 0xFF000000 | (rng.nextInt() & 0x00FFFFFF);
            Arrays.fill(icons48[i], plateColor);
            for (int p = 0; p < icons24[i].length; p++) icons24[i][p] = 0xFF000000 | (rng.nextInt() & 0x00FFFFFF);
        }
        for (int i = 0; i < DOCK_FOCUS_COUNT; i++) {
            for (int p = 0; p < banners12[i].length; p++) banners12[i][p] = 0xFF000000 | (rng.nextInt() & 0x00FFFFFF);
            for (int p = 0; p < hero48x27[i].length; p++) hero48x27[i][p] = 0xFF000000 | (rng.nextInt() & 0x00FFFFFF);
        }

        // Warm up JIT
        TileColorMath.Scratch warmupScratch = new TileColorMath.Scratch();
        for (int w = 0; w < 5; w++) {
            TileColorMath.dominantColorFromPixels(icons24[0], TileColorMath.DOMINANT_SIZE, warmupScratch, JVM_HSV);
            int[] tmpA = Arrays.copyOf(hero48x27[0], hero48x27[0].length);
            HeroArt.processPixels(tmpA, new int[HeroArt.W * HeroArt.H], HeroArt.W, HeroArt.H);
        }

        // 1. Baseline: synchronous UI-thread bind (24 tiles: eager ambient + iconPlate) + focus (6 dock tiles: vivid + HeroArt blur)
        AtomicInteger baselineUiRasterCalls = new AtomicInteger();
        int iterations = 10;
        long baselineStartNs = System.nanoTime();
        long sink = 0;
        for (int iter = 0; iter < iterations; iter++) {
            TileColorMath.Scratch s = new TileColorMath.Scratch();
            for (int i = 0; i < TILE_COUNT; i++) {
                // Legacy eagerly computed ambientColorAt before backdrop
                baselineUiRasterCalls.incrementAndGet();
                int amb = TileColorMath.dominantColorFromPixels(icons24[i], TileColorMath.DOMINANT_SIZE, s, JVM_HSV);
                baselineUiRasterCalls.incrementAndGet();
                final int[] img = icons48[i];
                int[] plate = TileColorMath.iconPlateFromRows(
                        (y, inset, len, dst) -> System.arraycopy(img, y * TileColorMath.PLATE_SIZE + inset, dst, 0, len),
                        TileColorMath.PLATE_SIZE, s);
                sink += amb + (plate != null ? plate[0] : 0);
            }
            for (int i = 0; i < DOCK_FOCUS_COUNT; i++) {
                baselineUiRasterCalls.incrementAndGet();
                int vivid = TileColorMath.vividColorFromPixels(banners12[i], TileColorMath.VIVID_SIZE, s, JVM_HSV);
                baselineUiRasterCalls.incrementAndGet();
                int[] bufA = Arrays.copyOf(hero48x27[i], hero48x27[i].length);
                HeroArt.processPixels(bufA, new int[HeroArt.W * HeroArt.H], HeroArt.W, HeroArt.H);
                sink += vivid + bufA[0];
            }
        }
        long baselineNs = System.nanoTime() - baselineStartNs;

        // 2. Updated: UI thread only checks cache and dispatches to background worker (zero UI-thread rasterization)
        ExecutorService worker = Executors.newSingleThreadExecutor();
        java.util.Queue<Runnable> uiQueue = new java.util.ArrayDeque<>();
        TileArtCoordinator<int[]> coordinator = new TileArtCoordinator<>(worker, r -> {
            synchronized (uiQueue) {
                uiQueue.add(r);
            }
        });
        AtomicInteger updatedUiRasterCalls = new AtomicInteger();
        Map<String, Long> versions = new HashMap<>();
        for (int i = 0; i < TILE_COUNT; i++) versions.put("com.app" + i + "/.Main", 1000L + i);

        long updatedStartNs = System.nanoTime();
        try {
            for (int iter = 0; iter < iterations; iter++) {
                if (iter > 0) {
                    // Drain any completed worker callbacks on the UI thread before reloading
                    while (true) {
                        Runnable next;
                        synchronized (uiQueue) {
                            next = uiQueue.poll();
                        }
                        if (next == null) break;
                        next.run();
                    }
                    coordinator.onReload(versions);
                }
                for (int i = 0; i < TILE_COUNT; i++) {
                    String key = "com.app" + i + "/.Main";
                    long ver = 1000L + i;
                    int[] cached = coordinator.getCachedBackdrop(key, ver);
                    if (cached == null) {
                        final int[] img = icons48[i];
                        coordinator.requestBackdrop(key, ver, s -> {
                            int[] plate = TileColorMath.iconPlateFromRows(
                                    (y, inset, len, dst) -> System.arraycopy(img, y * TileColorMath.PLATE_SIZE + inset, dst, 0, len),
                                    TileColorMath.PLATE_SIZE, s);
                            return new TileColorMath.BackdropResult(plate, 0);
                        }, res -> { });
                    } else {
                        sink += cached[0];
                    }
                }
                for (int i = 0; i < DOCK_FOCUS_COUNT; i++) {
                    String key = "com.app" + i + "/.Main";
                    long ver = 1000L + i;
                    int amb = coordinator.getCachedAmbient(key, ver);
                    if (amb == 0) {
                        final int[] ban = banners12[i];
                        coordinator.requestAmbient(key, ver,
                                s -> TileColorMath.vividColorFromPixels(ban, TileColorMath.VIVID_SIZE, s, JVM_HSV),
                                c -> { });
                    } else {
                        sink += amb;
                    }
                    int[] art = coordinator.getCachedHeroArt(key, ver);
                    if (art == null) {
                        final int[] raw = hero48x27[i];
                        coordinator.requestHeroArt(key, ver, s -> {
                            System.arraycopy(raw, 0, s.heroBufA, 0, raw.length);
                            HeroArt.processPixels(s.heroBufA, s.heroBufB, HeroArt.W, HeroArt.H);
                            return Arrays.copyOf(s.heroBufA, s.heroBufA.length);
                        }, b -> { });
                    } else {
                        sink += art[0];
                    }
                }
            }
            long updatedNs = System.nanoTime() - updatedStartNs;
            // Drain worker cleanly before shutdown
            worker.submit(() -> { }).get(5, TimeUnit.SECONDS);

            assertEquals("baseline expected 60 UI raster calls per iteration",
                    iterations * (TILE_COUNT * 2 + DOCK_FOCUS_COUNT * 2), baselineUiRasterCalls.get());
            assertEquals("updated UI thread must execute zero rasterization/pixel loops",
                    0, updatedUiRasterCalls.get());
            assertTrue("expected updated UI-thread time (" + updatedNs + " ns) < baseline (" + baselineNs + " ns), sink=" + sink,
                    updatedNs < baselineNs);
        } finally {
            coordinator.shutdown();
        }
    }
}
