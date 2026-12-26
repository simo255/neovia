package com.gathin.tvhome;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

/**
 * Plain JVM WCAG 2.2 SC 1.4.3 contrast verification for the shared wallpaper top scrim,
 * header labels, smoked unfocused pills, and wallpaper caption pill backdrop over pure white.
 */
public class WallpaperScrimTest {
    private static final double WCAG_AA_NORMAL_TEXT = 4.5;
    private static final double[] WHITE = {1.0, 1.0, 1.0};

    @Test
    public void headerTextExceedsWcagAaOverPureWhiteThroughTopScrim() {
        double[] topEdge = composite(scrimAtDp(0), WHITE);
        double[] greetingBand = composite(scrimAtDp(32), WHITE);
        double[] dateBand = composite(scrimAtDp(80), WHITE);

        assertTrue("greeting at top edge", contrast(WallpaperScrim.GREETING_TEXT_COLOR, topEdge) >= WCAG_AA_NORMAL_TEXT);
        assertTrue("greeting at 32dp", contrast(WallpaperScrim.GREETING_TEXT_COLOR, greetingBand) >= WCAG_AA_NORMAL_TEXT);
        assertTrue("date at top edge", contrast(WallpaperScrim.DATE_TEXT_COLOR, topEdge) >= WCAG_AA_NORMAL_TEXT);
        assertTrue("date at 80dp", contrast(WallpaperScrim.DATE_TEXT_COLOR, dateBand) >= WCAG_AA_NORMAL_TEXT);
    }

    @Test
    public void topScrimLeavesCenterArtworkUndimmed() {
        int bottomStop = scrimAtDp(WallpaperScrim.HEADER_SHADE_HEIGHT_DP);
        assertEquals(0, (bottomStop >>> 24) & 0xFF);
        int beyondScrim = scrimAtDp(WallpaperScrim.HEADER_SHADE_HEIGHT_DP + 100);
        assertEquals(0, (beyondScrim >>> 24) & 0xFF);
    }

    @Test
    public void smokedPillExceedsWcagAaOverPureWhite() {
        // Top of pill gradient exceeds 4.5:1 even without the top scrim underneath.
        double[] pillTopOverWhite = composite(WallpaperScrim.PILL_UNFOCUSED_START_COLOR, WHITE);
        assertTrue("pill top over white",
                contrast(WallpaperScrim.PILL_TEXT_COLOR, pillTopOverWhite) >= WCAG_AA_NORMAL_TEXT);

        // Bottom of pill gradient sits within the top scrim band (around 80dp) on wallpaper themes.
        double[] scrimMid = composite(scrimAtDp(80), WHITE);
        double[] pillBottomOverScrim = composite(WallpaperScrim.PILL_UNFOCUSED_END_COLOR, scrimMid);
        assertTrue("pill bottom over top scrim and white",
                contrast(WallpaperScrim.PILL_TEXT_COLOR, pillBottomOverScrim) >= WCAG_AA_NORMAL_TEXT);
    }

    @Test
    public void captionPillExceedsWcagAaOverPureWhite() {
        double[] captionBg = composite(WallpaperScrim.CAPTION_BG_COLOR, WHITE);
        assertTrue("caption text over dark pill on white",
                contrast(WallpaperScrim.CAPTION_TEXT_COLOR, captionBg) >= WCAG_AA_NORMAL_TEXT);
    }

    @Test
    public void scrimAttachesForWallpaperThemesAndSkipsSolidDarkThemes() {
        assertTrue(WallpaperScrim.shouldAttachHeaderShade(true, false));
        assertTrue(WallpaperScrim.shouldAttachHeaderShade(true, true));
        assertTrue(WallpaperScrim.shouldAttachHeaderShade(false, true));
        assertFalse(WallpaperScrim.shouldAttachHeaderShade(false, false));
    }

    /** Linearly interpolates the 3-stop TOP_BOTTOM header scrim gradient at a given y offset in dp. */
    private static int scrimAtDp(double dp) {
        int[] stops = WallpaperScrim.HEADER_SHADE_COLORS;
        if (dp <= 0) return stops[0];
        if (dp >= WallpaperScrim.HEADER_SHADE_HEIGHT_DP) return stops[stops.length - 1];
        double t = dp / WallpaperScrim.HEADER_SHADE_HEIGHT_DP;
        double scaled = t * (stops.length - 1);
        int index = (int) Math.floor(scaled);
        double local = scaled - index;
        int a0 = (stops[index] >>> 24) & 0xFF;
        int a1 = (stops[index + 1] >>> 24) & 0xFF;
        int a = (int) Math.round(a0 + (a1 - a0) * local);
        return a << 24;
    }

    private static double[] composite(int fgArgb, double[] bgRgb) {
        double alpha = ((fgArgb >>> 24) & 0xFF) / 255.0;
        double fr = ((fgArgb >>> 16) & 0xFF) / 255.0;
        double fg = ((fgArgb >>> 8) & 0xFF) / 255.0;
        double fb = (fgArgb & 0xFF) / 255.0;
        return new double[]{
                alpha * fr + (1.0 - alpha) * bgRgb[0],
                alpha * fg + (1.0 - alpha) * bgRgb[1],
                alpha * fb + (1.0 - alpha) * bgRgb[2]
        };
    }

    private static double contrast(int fgArgb, double[] bgRgb) {
        double[] fgRgb = composite(fgArgb, bgRgb);
        double l1 = relativeLuminance(fgRgb);
        double l2 = relativeLuminance(bgRgb);
        if (l1 < l2) {
            double tmp = l1;
            l1 = l2;
            l2 = tmp;
        }
        return (l1 + 0.05) / (l2 + 0.05);
    }

    private static double relativeLuminance(double[] rgb) {
        return 0.2126 * linearize(rgb[0]) + 0.7152 * linearize(rgb[1]) + 0.0722 * linearize(rgb[2]);
    }

    private static double linearize(double channel) {
        return channel <= 0.04045 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
    }
}
