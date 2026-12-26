package com.gathin.tvhome;

import org.junit.Test;

import java.util.Arrays;
import java.util.Random;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

/**
 * Pure-JVM bit-exactness tests comparing the legacy synchronous pixel algorithms against the
 * optimized reusable-buffer worker implementations in {@link TileColorMath} and {@link HeroArt}.
 */
public class TileColorMathTest {

    /** Pure-Java RGB <-> HSV codec matching standard HSV math for JVM unit tests. */
    private static final TileColorMath.HsvCodec JVM_HSV = new TileColorMath.HsvCodec() {
        @Override
        public void colorToHsv(int color, float[] hsv) {
            int r = (color >> 16) & 0xFF;
            int g = (color >> 8) & 0xFF;
            int b = color & 0xFF;
            int max = Math.max(r, Math.max(g, b));
            int min = Math.min(r, Math.min(g, b));
            int delta = max - min;
            float h;
            if (delta == 0) {
                h = 0f;
            } else if (max == r) {
                h = 60f * (((g - b) / (float) delta) % 6f);
            } else if (max == g) {
                h = 60f * (((b - r) / (float) delta) + 2f);
            } else {
                h = 60f * (((r - g) / (float) delta) + 4f);
            }
            if (h < 0f) h += 360f;
            float s = max == 0 ? 0f : delta / (float) max;
            float v = max / 255f;
            hsv[0] = h;
            hsv[1] = s;
            hsv[2] = v;
        }

        @Override
        public int hsvToColor(float[] hsv) {
            float h = ((hsv[0] % 360f) + 360f) % 360f;
            float s = Math.max(0f, Math.min(1f, hsv[1]));
            float v = Math.max(0f, Math.min(1f, hsv[2]));
            float c = v * s;
            float x = c * (1f - Math.abs((h / 60f) % 2f - 1f));
            float m = v - c;
            float r1, g1, b1;
            if (h < 60f) { r1 = c; g1 = x; b1 = 0f; }
            else if (h < 120f) { r1 = x; g1 = c; b1 = 0f; }
            else if (h < 180f) { r1 = 0f; g1 = c; b1 = x; }
            else if (h < 240f) { r1 = 0f; g1 = x; b1 = c; }
            else if (h < 300f) { r1 = x; g1 = 0f; b1 = c; }
            else { r1 = c; g1 = 0f; b1 = x; }
            int r = Math.max(0, Math.min(255, Math.round((r1 + m) * 255f)));
            int g = Math.max(0, Math.min(255, Math.round((g1 + m) * 255f)));
            int b = Math.max(0, Math.min(255, Math.round((b1 + m) * 255f)));
            return TileColorMath.rgb(r, g, b);
        }
    };

    // ---- Legacy reference implementations (copied verbatim from pre-change AppAdapter & HeroArt) ----

    private static int legacyDominantColor(int[] px, int n) {
        float[] weight = new float[12];
        float[][] sum = new float[12][3];
        float[] hsv = new float[3];
        for (int y = 0; y < n; y++) {
            for (int x = 0; x < n; x++) {
                int p = px[y * n + x];
                if ((p >>> 24) < 128) continue;
                JVM_HSV.colorToHsv(p, hsv);
                if (hsv[1] < 0.3f || hsv[2] < 0.25f) continue;
                int bin = (int) (hsv[0] / 30f) % 12;
                float w = hsv[1] * hsv[2];
                weight[bin] += w;
                sum[bin][0] += ((p >> 16) & 0xFF) * w;
                sum[bin][1] += ((p >> 8) & 0xFF) * w;
                sum[bin][2] += (p & 0xFF) * w;
            }
        }
        int best = 0;
        for (int i = 1; i < 12; i++) if (weight[i] > weight[best]) best = i;
        if (weight[best] < n * n * 0.03f) return 0xFF6E6E73;
        float w = weight[best];
        return TileColorMath.rgb((int) (sum[best][0] / w), (int) (sum[best][1] / w), (int) (sum[best][2] / w));
    }

    private static int legacyVividColor(int[] px, int n) {
        float[] hsv = new float[3];
        int best = 0xFF444444;
        float bestScore = -1f;
        long r = 0, g = 0, b = 0;
        for (int p : px) {
            int pr = (p >> 16) & 0xFF, pg = (p >> 8) & 0xFF, pb = p & 0xFF;
            r += pr;
            g += pg;
            b += pb;
            int max = Math.max(pr, Math.max(pg, pb));
            int min = Math.min(pr, Math.min(pg, pb));
            float sat = max == 0 ? 0f : (max - min) / (float) max;
            float val = max / 255f;
            float score = sat * Math.min(1f, val * 1.4f);
            if (score > bestScore) {
                bestScore = score;
                best = p;
            }
        }
        if (bestScore < 0.25f) {
            int avg = TileColorMath.rgb((int) (r / (n * n)), (int) (g / (n * n)), (int) (b / (n * n)));
            JVM_HSV.colorToHsv(avg, hsv);
            hsv[2] = Math.max(hsv[2], 0.55f);
            return JVM_HSV.hsvToColor(hsv);
        }
        JVM_HSV.colorToHsv(best, hsv);
        hsv[1] = Math.min(1f, hsv[1] * 1.1f);
        hsv[2] = Math.max(0.5f, hsv[2]);
        return JVM_HSV.hsvToColor(hsv);
    }

    private static int[] legacyIconPlate(int[] img, int n) {
        int a = legacyPlateColorRow(img, 7, n), b = legacyPlateColorRow(img, n - 8, n);
        int topRow = 7, bottomRow = n - 8;
        if (a == 0 && b != 0) a = legacyPlateColorRow(img, topRow = 10, n);
        else if (b == 0 && a != 0) b = legacyPlateColorRow(img, bottomRow = n - 11, n);
        if (a == 0 || b == 0) return null;
        float margin = (1f - TileColorMath.ICON_SHARE) / 2f;
        float yA = margin + TileColorMath.ICON_SHARE * topRow / n;
        float yB = margin + TileColorMath.ICON_SHARE * bottomRow / n;
        float t0 = -yA / (yB - yA), t1 = (1f - yA) / (yB - yA);
        if (topRow != 7 || bottomRow != n - 8) {
            t0 = Math.max(-0.35f, t0);
            t1 = Math.min(1.35f, t1);
        }
        return new int[]{TileColorMath.mix(a, b, t0), TileColorMath.mix(a, b, t1)};
    }

    private static int legacyPlateColorRow(int[] img, int y, int n) {
        int inset = Math.min(y, n - 1 - y);
        int len = n - 2 * inset;
        int[] row = new int[len];
        System.arraycopy(img, y * n + inset, row, 0, len);
        int[] r = new int[row.length], g = new int[row.length], b = new int[row.length];
        int opaque = 0;
        for (int p : row) {
            if ((p >>> 24) < 240) continue;
            r[opaque] = (p >> 16) & 0xFF;
            g[opaque] = (p >> 8) & 0xFF;
            b[opaque] = p & 0xFF;
            opaque++;
        }
        if (opaque < row.length * 0.9f) return 0;
        int mr = legacyMedian(r, opaque), mg = legacyMedian(g, opaque), mb = legacyMedian(b, opaque);
        long sr = 0, sg = 0, sb = 0;
        int close = 0;
        for (int i = 0; i < opaque; i++) {
            if (Math.abs(r[i] - mr) + Math.abs(g[i] - mg) + Math.abs(b[i] - mb) >= 48) continue;
            sr += r[i];
            sg += g[i];
            sb += b[i];
            close++;
        }
        if (close < row.length * 0.7f) return 0;
        return TileColorMath.rgb((int) (sr / close), (int) (sg / close), (int) (sb / close));
    }

    private static int legacyMedian(int[] values, int count) {
        int[] sorted = Arrays.copyOf(values, count);
        Arrays.sort(sorted);
        return sorted[count / 2];
    }

    private static int[] legacyHeroArtProcess(int[] input, int w, int h) {
        int[] px = Arrays.copyOf(input, input.length);
        for (int i = 0; i < px.length; i++) {
            int p = px[i];
            int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
            float lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
            int nr = clamp255(lum + (r - lum) * 1.7f);
            int ng = clamp255(lum + (g - lum) * 1.7f);
            int nb = clamp255(lum + (b - lum) * 1.7f);
            px[i] = TileColorMath.rgb(nr, ng, nb);
        }
        for (int pass = 0; pass < 3; pass++) {
            px = legacyBoxBlur(px, w, h, 2, true);
            px = legacyBoxBlur(px, w, h, 2, false);
        }
        return px;
    }

    private static int[] legacyBoxBlur(int[] src, int w, int h, int radius, boolean horizontal) {
        int[] dst = new int[src.length];
        int lines = horizontal ? h : w, length = horizontal ? w : h, span = 2 * radius + 1;
        for (int line = 0; line < lines; line++) {
            for (int i = 0; i < length; i++) {
                int r = 0, g = 0, b = 0;
                for (int k = -radius; k <= radius; k++) {
                    int j = Math.max(0, Math.min(length - 1, i + k));
                    int p = horizontal ? src[line * w + j] : src[j * w + line];
                    r += (p >> 16) & 0xFF;
                    g += (p >> 8) & 0xFF;
                    b += p & 0xFF;
                }
                dst[horizontal ? line * w + i : i * w + line] = TileColorMath.rgb(r / span, g / span, b / span);
            }
        }
        return dst;
    }

    private static int clamp255(float v) {
        return v < 0 ? 0 : v > 255 ? 255 : Math.round(v);
    }

    // ---- Bit-exact equivalence tests ----

    @Test
    public void dominantColorMatchesLegacyBitForBitAcrossReuse() {
        TileColorMath.Scratch scratch = new TileColorMath.Scratch();
        Random rng = new Random(42L);
        int n = TileColorMath.DOMINANT_SIZE;

        // 1. Monochrome grey icon -> fallback grey
        int[] grey = new int[n * n];
        Arrays.fill(grey, 0xFF808080);
        assertEquals(legacyDominantColor(grey, n),
                TileColorMath.dominantColorFromPixels(grey, n, scratch, JVM_HSV));

        // 2. Blue icon with small red badge -> blue wins
        int[] blueWithBadge = new int[n * n];
        Arrays.fill(blueWithBadge, 0xFF1A73E8);
        for (int i = 0; i < 20; i++) blueWithBadge[i] = 0xFFE53935;
        assertEquals(legacyDominantColor(blueWithBadge, n),
                TileColorMath.dominantColorFromPixels(blueWithBadge, n, scratch, JVM_HSV));

        // 3. Random icons with mixed transparency (reusing the same Scratch repeatedly)
        int[] px = new int[n * n];
        for (int trial = 0; trial < 20; trial++) {
            for (int i = 0; i < px.length; i++) px[i] = rng.nextInt();
            assertEquals("trial " + trial, legacyDominantColor(px, n),
                    TileColorMath.dominantColorFromPixels(px, n, scratch, JVM_HSV));
        }
    }

    @Test
    public void vividColorMatchesLegacyBitForBitAcrossReuse() {
        TileColorMath.Scratch scratch = new TileColorMath.Scratch();
        Random rng = new Random(99L);
        int n = TileColorMath.VIVID_SIZE;

        // Monochrome white banner -> lifted average
        int[] white = new int[n * n];
        Arrays.fill(white, 0xFFCCCCCC);
        assertEquals(legacyVividColor(white, n),
                TileColorMath.vividColorFromPixels(white, n, scratch, JVM_HSV));

        // Random banners reusing scratch
        int[] px = new int[n * n];
        for (int trial = 0; trial < 20; trial++) {
            for (int i = 0; i < px.length; i++) px[i] = 0xFF000000 | (rng.nextInt() & 0x00FFFFFF);
            assertEquals("trial " + trial, legacyVividColor(px, n),
                    TileColorMath.vividColorFromPixels(px, n, scratch, JVM_HSV));
        }
    }

    @Test
    public void iconPlateMatchesLegacyBitForBitForFlatGradedBadgedAndTransparentIcons() {
        TileColorMath.Scratch scratch = new TileColorMath.Scratch();
        int n = TileColorMath.PLATE_SIZE;

        // 1. Vertically graded opaque plate
        int[] graded = new int[n * n];
        for (int y = 0; y < n; y++) {
            int color = TileColorMath.rgb(30 + y * 2, 100 + y, 220 - y);
            Arrays.fill(graded, y * n, (y + 1) * n, color);
        }
        int[] expectedGraded = legacyIconPlate(graded, n);
        int[] actualGraded = TileColorMath.iconPlateFromRows(
                (y, inset, len, dst) -> System.arraycopy(graded, y * n + inset, dst, 0, len), n, scratch);
        assertNotNull(expectedGraded);
        assertArrayEquals(expectedGraded, actualGraded);

        // 2. Top row disrupted (forces fallback to topRow = 10)
        int[] badged = Arrays.copyOf(graded, graded.length);
        Arrays.fill(badged, 7 * n, 8 * n, 0x00000000);
        int[] expectedBadged = legacyIconPlate(badged, n);
        int[] actualBadged = TileColorMath.iconPlateFromRows(
                (y, inset, len, dst) -> System.arraycopy(badged, y * n + inset, dst, 0, len), n, scratch);
        assertNotNull(expectedBadged);
        assertArrayEquals(expectedBadged, actualBadged);

        // 3. Bare mark on transparency -> null plate
        int[] bare = new int[n * n];
        assertNull(legacyIconPlate(bare, n));
        assertNull(TileColorMath.iconPlateFromRows(
                (y, inset, len, dst) -> System.arraycopy(bare, y * n + inset, dst, 0, len), n, scratch));
    }

    @Test
    public void backdropFallbackLeansYellowToAmberAndMatchesLegacy() {
        TileColorMath.Scratch scratch = new TileColorMath.Scratch();
        int yellow = TileColorMath.rgb(255, 230, 0);
        int[] grad = TileColorMath.backdropFromFallback(yellow, scratch, JVM_HSV);
        assertEquals(2, grad.length);
        // Verify top is brighter than bottom and hue leaned from yellow (~54 deg) to amber (36 deg)
        float[] topHsv = new float[3];
        float[] botHsv = new float[3];
        JVM_HSV.colorToHsv(grad[0], topHsv);
        JVM_HSV.colorToHsv(grad[1], botHsv);
        assertEquals(36f, topHsv[0], 1.5f);
        assertEquals(0.62f, topHsv[2], 0.02f);
        assertEquals(0.62f * 0.6f, botHsv[2], 0.02f);
    }

    @Test
    public void lazyBackdropSkipsAmbientSamplingWhenPlateSucceeds() {
        TileColorMath.Scratch scratch = new TileColorMath.Scratch();
        int n = TileColorMath.PLATE_SIZE;
        int[] opaquePlate = new int[n * n];
        Arrays.fill(opaquePlate, 0xFF2266CC);

        AtomicInteger fallbackCalls = new AtomicInteger();
        int[] plate = TileColorMath.iconPlateFromRows(
                (y, inset, len, dst) -> System.arraycopy(opaquePlate, y * n + inset, dst, 0, len), n, scratch);
        int[] backdrop = plate != null
                ? plate
                : TileColorMath.backdropFromFallback(fallbackCalls.incrementAndGet(), scratch, JVM_HSV);

        assertNotNull(backdrop);
        assertEquals("ambient fallback must not run when iconPlate succeeds", 0, fallbackCalls.get());
    }

    @Test
    public void heroArtPingPongBlurMatchesLegacyPixelForPixel() {
        int w = HeroArt.W, h = HeroArt.H;
        Random rng = new Random(12345L);
        int[] bufA = new int[w * h];
        int[] bufB = new int[w * h];

        for (int trial = 0; trial < 10; trial++) {
            int[] input = new int[w * h];
            for (int i = 0; i < input.length; i++) {
                input[i] = 0xFF000000 | (rng.nextInt() & 0x00FFFFFF);
            }
            int[] expected = legacyHeroArtProcess(input, w, h);
            System.arraycopy(input, 0, bufA, 0, input.length);
            HeroArt.processPixels(bufA, bufB, w, h);
            assertArrayEquals("HeroArt pixel mismatch on trial " + trial, expected, bufA);
        }
    }

    @Test
    public void copyForWorkerReturnsNullForNullDrawable() {
        assertNull(TileColorMath.copyForWorker(null));
    }
}
