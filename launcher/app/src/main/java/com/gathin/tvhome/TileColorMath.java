package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;

import java.util.Arrays;

/**
 * Pixel sampling math for tile plates, backdrops, and ambient colours.
 * <p>
 * Pure-JVM pixel methods operate on caller-supplied {@link Scratch} buffers so the single-thread
 * background sampler performs zero per-pixel JNI calls and zero per-row allocations while
 * preserving exact RGB outputs.
 */
final class TileColorMath {
    static final int DOMINANT_SIZE = 24;
    static final int VIVID_SIZE = 12;
    static final int PLATE_SIZE = 48;
    static final float ICON_SHARE = 0.62f;
    static final int DEFAULT_DOMINANT = 0xFF6E6E73;
    static final int DEFAULT_VIVID = 0xFF444444;

    private TileColorMath() {
    }

    /** Abstraction over Android's {@link Color#colorToHSV}/{@link Color#HSVToColor} for pure-JVM tests. */
    interface HsvCodec {
        void colorToHsv(int color, float[] hsv);
        int hsvToColor(float[] hsv);

        HsvCodec ANDROID = new HsvCodec() {
            @Override
            public void colorToHsv(int color, float[] hsv) {
                Color.colorToHSV(color, hsv);
            }

            @Override
            public int hsvToColor(float[] hsv) {
                return Color.HSVToColor(hsv);
            }
        };
    }

    /** Reads one horizontal inset span of a square bitmap into {@code dst}. */
    interface RowReader {
        void readRow(int y, int inset, int length, int[] dst);
    }

    /** Result of computing a tile's backdrop: the 2-colour gradient and any fallback ambient colour sampled. */
    static final class BackdropResult {
        final int[] backdrop;
        /** Non-zero only when {@code iconPlate} returned null and a fresh ambient colour was sampled. */
        final int computedAmbient;

        BackdropResult(int[] backdrop, int computedAmbient) {
            this.backdrop = backdrop;
            this.computedAmbient = computedAmbient;
        }
    }

    /** Reusable buffers owned exclusively by the single background sampler thread. */
    static final class Scratch {
        final int[] dominantPixels = new int[DOMINANT_SIZE * DOMINANT_SIZE];
        final int[] vividPixels = new int[VIVID_SIZE * VIVID_SIZE];
        final int[] plateRow = new int[PLATE_SIZE];
        final int[] plateR = new int[PLATE_SIZE];
        final int[] plateG = new int[PLATE_SIZE];
        final int[] plateB = new int[PLATE_SIZE];
        final int[] plateSort = new int[PLATE_SIZE];
        final int[] heroBufA = new int[HeroArt.W * HeroArt.H];
        final int[] heroBufB = new int[HeroArt.W * HeroArt.H];
        final float[] hsv = new float[3];
        final float[] weight = new float[12];
        final float[][] sum = new float[12][3];
    }

    /**
     * Returns a private mutated copy safe to draw on a worker thread, or {@code null} when the
     * drawable has no {@link Drawable.ConstantState} so a live tile drawable is never mutated off-thread.
     */
    static Drawable copyForWorker(Drawable live) {
        if (live == null) return null;
        Drawable.ConstantState state = live.getConstantState();
        return state != null ? state.newDrawable().mutate() : null;
    }

    static int dominantColor(Drawable privateCopy, Scratch scratch) {
        if (privateCopy == null) return DEFAULT_DOMINANT;
        int n = DOMINANT_SIZE;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        privateCopy.setBounds(0, 0, n, n);
        privateCopy.draw(new Canvas(bmp));
        bmp.getPixels(scratch.dominantPixels, 0, n, 0, 0, n, n);
        bmp.recycle();
        return dominantColorFromPixels(scratch.dominantPixels, n, scratch, HsvCodec.ANDROID);
    }

    static int dominantColorFromPixels(int[] px, int n, Scratch scratch, HsvCodec hsvCodec) {
        float[] weight = scratch.weight;
        float[][] sum = scratch.sum;
        float[] hsv = scratch.hsv;
        Arrays.fill(weight, 0f);
        for (int i = 0; i < 12; i++) {
            sum[i][0] = 0f;
            sum[i][1] = 0f;
            sum[i][2] = 0f;
        }
        int total = n * n;
        for (int i = 0; i < total; i++) {
            int p = px[i];
            if ((p >>> 24) < 128) continue;
            hsvCodec.colorToHsv(p, hsv);
            if (hsv[1] < 0.3f || hsv[2] < 0.25f) continue;   // white, grey and black carry no hue
            int bin = (int) (hsv[0] / 30f) % 12;
            float w = hsv[1] * hsv[2];
            weight[bin] += w;
            sum[bin][0] += ((p >> 16) & 0xFF) * w;
            sum[bin][1] += ((p >> 8) & 0xFF) * w;
            sum[bin][2] += (p & 0xFF) * w;
        }
        int best = 0;
        for (int i = 1; i < 12; i++) if (weight[i] > weight[best]) best = i;
        if (weight[best] < total * 0.03f) return DEFAULT_DOMINANT;   // a monochrome icon, like a grey gear
        float w = weight[best];
        return rgb((int) (sum[best][0] / w), (int) (sum[best][1] / w), (int) (sum[best][2] / w));
    }

    static int vividColor(Drawable privateCopy, Scratch scratch) {
        if (privateCopy == null) return DEFAULT_VIVID;
        int n = VIVID_SIZE;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        privateCopy.setBounds(0, 0, n, n);
        privateCopy.draw(new Canvas(bmp));
        bmp.getPixels(scratch.vividPixels, 0, n, 0, 0, n, n);
        bmp.recycle();
        return vividColorFromPixels(scratch.vividPixels, n, scratch, HsvCodec.ANDROID);
    }

    static int vividColorFromPixels(int[] px, int n, Scratch scratch, HsvCodec hsvCodec) {
        float[] hsv = scratch.hsv;
        int best = DEFAULT_VIVID;
        float bestScore = -1f;
        long r = 0, g = 0, b = 0;
        int total = n * n;
        for (int i = 0; i < total; i++) {
            int p = px[i];
            int pr = (p >> 16) & 0xFF, pg = (p >> 8) & 0xFF, pb = p & 0xFF;
            r += pr;
            g += pg;
            b += pb;
            int max = Math.max(pr, Math.max(pg, pb));
            int min = Math.min(pr, Math.min(pg, pb));
            float sat = max == 0 ? 0f : (max - min) / (float) max;
            float val = max / 255f;
            float score = sat * Math.min(1f, val * 1.4f);   // saturated and not too dark
            if (score > bestScore) {
                bestScore = score;
                best = p;
            }
        }
        if (bestScore < 0.25f) {   // nearly monochrome banner (e.g. white): use its average, lifted
            int avg = rgb((int) (r / total), (int) (g / total), (int) (b / total));
            hsvCodec.colorToHsv(avg, hsv);
            hsv[2] = Math.max(hsv[2], 0.55f);
            return hsvCodec.hsvToColor(hsv);
        }
        hsvCodec.colorToHsv(best, hsv);
        hsv[1] = Math.min(1f, hsv[1] * 1.1f);
        hsv[2] = Math.max(0.5f, hsv[2]);
        return hsvCodec.hsvToColor(hsv);
    }

    /**
     * Computes a tile's backdrop gradient, trying {@link #iconPlate} first and only computing the
     * fallback ambient colour when {@code iconPlate} returns {@code null} and {@code cachedAmbient == 0}.
     */
    static BackdropResult backdrop(Drawable privateCopy, int cachedAmbient, boolean useDominant, Scratch scratch) {
        int[] plate = iconPlate(privateCopy, scratch);
        if (plate != null) return new BackdropResult(plate, 0);
        int fallback = cachedAmbient != 0
                ? cachedAmbient
                : (useDominant ? dominantColor(privateCopy, scratch) : vividColor(privateCopy, scratch));
        int[] gradient = backdropFromFallback(fallback, scratch, HsvCodec.ANDROID);
        return new BackdropResult(gradient, cachedAmbient == 0 ? fallback : 0);
    }

    static int[] backdropFromFallback(int fallback, Scratch scratch, HsvCodec hsvCodec) {
        float[] hsv = scratch.hsv;
        hsvCodec.colorToHsv(fallback, hsv);
        // Yellow darkened turns olive: lean it to amber instead.
        if (hsv[0] > 42f && hsv[0] < 70f && hsv[1] > 0.3f) hsv[0] = 36f;
        hsv[2] = Math.min(hsv[2], 0.62f);
        int top = hsvCodec.hsvToColor(hsv);
        hsv[2] *= 0.6f;
        return new int[]{top, hsvCodec.hsvToColor(hsv)};
    }

    static int[] iconPlate(Drawable privateCopy, Scratch scratch) {
        if (privateCopy == null) return null;
        int n = PLATE_SIZE;
        Bitmap bmp = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        privateCopy.setBounds(0, 0, n, n);
        privateCopy.draw(new Canvas(bmp));
        int[] result = iconPlateFromRows(
                (y, inset, length, dst) -> bmp.getPixels(dst, 0, length, inset, y, length, 1), n, scratch);
        bmp.recycle();
        return result;
    }

    static int[] iconPlateFromRows(RowReader reader, int n, Scratch scratch) {
        // Just inside a rounded square's corners; one side may go a step further in, past a corner badge.
        // An icon padded on both sides is a small plate in the middle, which no fill would meet.
        int a = plateColorRow(reader, 7, n, scratch), b = plateColorRow(reader, n - 8, n, scratch);
        int topRow = 7, bottomRow = n - 8;
        if (a == 0 && b != 0) a = plateColorRow(reader, topRow = 10, n, scratch);
        else if (b == 0 && a != 0) b = plateColorRow(reader, bottomRow = n - 11, n, scratch);
        if (a == 0 || b == 0) return null;
        // The sampled rows sit at these heights of the tile; extend the line through them to its edges. A row
        // taken further in sits on artwork-side plate, so its slope is less certain: cap how far it reaches.
        float margin = (1f - ICON_SHARE) / 2f;
        float yA = margin + ICON_SHARE * topRow / n, yB = margin + ICON_SHARE * bottomRow / n;
        float t0 = -yA / (yB - yA), t1 = (1f - yA) / (yB - yA);
        if (topRow != 7 || bottomRow != n - 8) {
            t0 = Math.max(-0.35f, t0);
            t1 = Math.min(1.35f, t1);
        }
        return new int[]{mix(a, b, t0), mix(a, b, t1)};
    }

    private static int plateColorRow(RowReader reader, int y, int n, Scratch scratch) {
        int inset = Math.min(y, n - 1 - y);
        int length = n - 2 * inset;
        reader.readRow(y, inset, length, scratch.plateRow);
        return plateColor(scratch.plateRow, length, scratch);
    }

    /** The colour most of a row shares, ignoring artwork that crosses it; 0 if the row is not mostly plate. */
    static int plateColor(int[] row, int length, Scratch scratch) {
        int[] r = scratch.plateR, g = scratch.plateG, b = scratch.plateB;
        int opaque = 0;
        for (int i = 0; i < length; i++) {
            int p = row[i];
            if ((p >>> 24) < 240) continue;
            r[opaque] = (p >> 16) & 0xFF;
            g[opaque] = (p >> 8) & 0xFF;
            b[opaque] = p & 0xFF;
            opaque++;
        }
        if (opaque < length * 0.9f) return 0;
        int mr = median(r, opaque, scratch.plateSort);
        int mg = median(g, opaque, scratch.plateSort);
        int mb = median(b, opaque, scratch.plateSort);
        long sr = 0, sg = 0, sb = 0;
        int close = 0;
        for (int i = 0; i < opaque; i++) {
            if (Math.abs(r[i] - mr) + Math.abs(g[i] - mg) + Math.abs(b[i] - mb) >= 48) continue;
            sr += r[i];
            sg += g[i];
            sb += b[i];
            close++;
        }
        if (close < length * 0.7f) return 0;
        return rgb((int) (sr / close), (int) (sg / close), (int) (sb / close));
    }

    private static int median(int[] values, int count, int[] sortBuf) {
        System.arraycopy(values, 0, sortBuf, 0, count);
        Arrays.sort(sortBuf, 0, count);
        return sortBuf[count / 2];
    }

    /** a + (b - a) * t per channel, clamped; t outside 0..1 extrapolates. */
    static int mix(int a, int b, float t) {
        int ar = (a >> 16) & 0xFF, ag = (a >> 8) & 0xFF, ab = a & 0xFF;
        int br = (b >> 16) & 0xFF, bg = (b >> 8) & 0xFF, bb = b & 0xFF;
        return rgb(clamp(ar + (br - ar) * t), clamp(ag + (bg - ag) * t), clamp(ab + (bb - ab) * t));
    }

    private static int clamp(float v) {
        return Math.max(0, Math.min(255, Math.round(v)));
    }

    static int rgb(int r, int g, int b) {
        return (0xFF << 24) | (r << 16) | (g << 8) | b;
    }
}
