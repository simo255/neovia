package com.gathin.tvhome;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;

/**
 * The cinematic shelf's backdrop: an app's artwork reduced to 48×27 pixels, saturated and smoothed,
 * then stretched over the screen by its ImageView. Bilinear filtering of an image that small is a
 * blur that costs one tiny texture; a real blur would mean RenderScript or a shader pass per frame,
 * which a 1 GB TV cannot spare.
 */
final class HeroArt {
    static final int W = 48, H = 27;
    private static final float SATURATION = 1.7f;

    private HeroArt() {
    }

    /** The softened artwork, about 5 KB; null when there is nothing to draw. */
    static Bitmap from(Drawable live) {
        return fromCopy(TileColorMath.copyForWorker(live), new int[W * H], new int[W * H]);
    }

    /**
     * Builds softened artwork from a private mutated drawable copy using caller-supplied ping-pong
     * buffers ({@code bufA} and {@code bufB}, each of length {@code W * H}).
     */
    static Bitmap fromCopy(Drawable privateCopy, int[] bufA, int[] bufB) {
        if (privateCopy == null) return null;
        Bitmap big = Bitmap.createBitmap(W * 4, H * 4, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(big);
        c.drawColor(Color.BLACK);
        privateCopy.setBounds(0, 0, big.getWidth(), big.getHeight());
        privateCopy.draw(c);
        // Halve twice: each filtered halving averages 2×2 pixels, where one 4× step would skip most of them.
        Bitmap half = Bitmap.createScaledBitmap(big, W * 2, H * 2, true);
        big.recycle();
        Bitmap small = Bitmap.createScaledBitmap(half, W, H, true);
        half.recycle();

        small.getPixels(bufA, 0, W, 0, 0, W, H);
        processPixels(bufA, bufB, W, H);
        Bitmap out = small.isMutable() ? small : small.copy(Bitmap.Config.ARGB_8888, true);
        if (out != small) small.recycle();
        out.setPixels(bufA, 0, W, 0, 0, W, H);
        return out;
    }

    /** Saturates {@code bufA} in place and runs three horizontal+vertical box blur passes using {@code bufB}. */
    static void processPixels(int[] bufA, int[] bufB, int w, int h) {
        saturate(bufA, w * h);
        // Three box passes approximate a gaussian, so the stretched image shows no seams between pixels.
        for (int pass = 0; pass < 3; pass++) {
            boxBlur(bufA, bufB, w, h, 2, true);
            boxBlur(bufB, bufA, w, h, 2, false);
        }
    }

    private static void saturate(int[] px, int count) {
        for (int i = 0; i < count; i++) {
            int p = px[i];
            int r = (p >> 16) & 0xFF, g = (p >> 8) & 0xFF, b = p & 0xFF;
            float lum = 0.2126f * r + 0.7152f * g + 0.0722f * b;
            px[i] = TileColorMath.rgb(clamp(lum + (r - lum) * SATURATION), clamp(lum + (g - lum) * SATURATION),
                    clamp(lum + (b - lum) * SATURATION));
        }
    }

    private static int clamp(float v) {
        return v < 0 ? 0 : v > 255 ? 255 : Math.round(v);
    }

    /** One box blur pass along rows (horizontal) or columns, edges clamped, writing into {@code dst}. */
    static void boxBlur(int[] src, int[] dst, int w, int h, int radius, boolean horizontal) {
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
    }
}
