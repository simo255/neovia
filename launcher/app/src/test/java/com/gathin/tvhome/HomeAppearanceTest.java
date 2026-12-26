package com.gathin.tvhome;

import org.junit.Test;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** Plain JVM tests for Nocturne circular header icon tint states and contrast. */
public class HomeAppearanceTest {

    @Test
    public void focusedCircularHeaderIconUsesDarkInkWithSufficientContrast() {
        int focusedColor = HomeAppearance.roundHeaderIconColorForState(android.R.attr.state_focused);
        assertEquals(HomeAppearance.INK, focusedColor);
        double ratio = contrastRatio(focusedColor, HomeAppearance.TEXT);
        assertTrue("Expected >= 3.0:1 WCAG 2.2 SC 1.4.11 contrast, got " + ratio, ratio >= 3.0);
    }

    @Test
    public void focusedWinsOverSelectedForHeldCircularButtons() {
        assertEquals(
                HomeAppearance.INK,
                HomeAppearance.roundHeaderIconColorForState(
                        android.R.attr.state_selected,
                        android.R.attr.state_focused));
        assertArrayEquals(
                new int[]{android.R.attr.state_focused},
                HomeAppearance.ROUND_HEADER_ICON_STATES[0]);
    }

    @Test
    public void selectedAndDefaultStatesStayLegibleOnDarkSurfaces() {
        assertEquals(
                HomeAppearance.TEXT,
                HomeAppearance.roundHeaderIconColorForState(android.R.attr.state_selected));
        assertEquals(
                HomeAppearance.MUTED,
                HomeAppearance.roundHeaderIconColorForState());
        assertEquals(
                HomeAppearance.ROUND_HEADER_ICON_STATES.length,
                HomeAppearance.ROUND_HEADER_ICON_COLORS.length);
    }

    private static double contrastRatio(int a, int b) {
        double l1 = relativeLuminance(a);
        double l2 = relativeLuminance(b);
        return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
    }

    private static double relativeLuminance(int argb) {
        double r = linearize(((argb >> 16) & 0xFF) / 255.0);
        double g = linearize(((argb >> 8) & 0xFF) / 255.0);
        double b = linearize((argb & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearize(double channel) {
        return channel <= 0.04045 ? channel / 12.92 : Math.pow((channel + 0.055) / 1.055, 2.4);
    }
}
