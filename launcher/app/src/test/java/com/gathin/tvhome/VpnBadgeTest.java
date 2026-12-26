package com.gathin.tvhome;

import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.assertTrue;

/**
 * WCAG 2.2 contrast checks for {@link VpnBadge} fill/ink constants against focused and unfocused
 * {@code pill_bg.xml} surfaces, plus the shared {@code popup_text_secondary} token over
 * {@code glass_panel.xml}.
 */
public class VpnBadgeTest {

    private static final double MIN_TEXT_CONTRAST = 4.5;
    private static final double MIN_NON_TEXT_CONTRAST = 3.0;

    // pill_bg.xml surfaces
    private static final int PILL_FOCUSED = 0xF5FFFFFF;
    private static final int PILL_UNFOCUSED_MID = 0x21FFFFFF;
    private static final int PILL_UNFOCUSED_END = 0x14FFFFFF;

    // glass_panel.xml gradient stops
    private static final int GLASS_PANEL_START = 0xF22A2A2E;
    private static final int GLASS_PANEL_END = 0xF5161618;

    private static final int BLACK = 0xFF000000;
    private static final int WHITE = 0xFFFFFFFF;

    @Test
    public void activeBadgeTextMeetsWcagAaContrast() {
        double ratio = contrastRatio(VpnBadge.INK, VpnBadge.GREEN);
        assertTrue("Expected active VPN text contrast >= 4.5:1, got " + ratio, ratio >= MIN_TEXT_CONTRAST);
    }

    @Test
    public void offBadgeTextMeetsWcagAaContrast() {
        double ratio = contrastRatio(VpnBadge.INK_OFF, VpnBadge.RED);
        assertTrue("Expected VPN-off text contrast >= 4.5:1, got " + ratio, ratio >= MIN_TEXT_CONTRAST);
    }

    @Test
    public void badgesMeetNonTextContrastOnFocusedPill() {
        int focusedOverBlack = compositeOver(PILL_FOCUSED, BLACK);
        int focusedOverWhite = compositeOver(PILL_FOCUSED, WHITE);

        double greenOnBlack = contrastRatio(VpnBadge.GREEN, focusedOverBlack);
        double greenOnWhite = contrastRatio(VpnBadge.GREEN, focusedOverWhite);
        double redOnBlack = contrastRatio(VpnBadge.RED, focusedOverBlack);
        double redOnWhite = contrastRatio(VpnBadge.RED, focusedOverWhite);

        assertTrue("Active VPN capsule vs focused pill over black: " + greenOnBlack,
                greenOnBlack >= MIN_NON_TEXT_CONTRAST);
        assertTrue("Active VPN capsule vs focused pill over white: " + greenOnWhite,
                greenOnWhite >= MIN_NON_TEXT_CONTRAST);
        assertTrue("VPN-off capsule vs focused pill over black: " + redOnBlack,
                redOnBlack >= MIN_NON_TEXT_CONTRAST);
        assertTrue("VPN-off capsule vs focused pill over white: " + redOnWhite,
                redOnWhite >= MIN_NON_TEXT_CONTRAST);
    }

    @Test
    public void badgesMeetNonTextContrastOnUnfocusedPill() {
        int unfocusedMidOverBlack = compositeOver(PILL_UNFOCUSED_MID, BLACK);
        int unfocusedEndOverBlack = compositeOver(PILL_UNFOCUSED_END, BLACK);
        int unfocusedOverWhite = compositeOver(PILL_UNFOCUSED_MID, WHITE);

        double greenMidBlack = contrastRatio(VpnBadge.GREEN, unfocusedMidOverBlack);
        double greenEndBlack = contrastRatio(VpnBadge.GREEN, unfocusedEndOverBlack);
        double greenWhite = contrastRatio(VpnBadge.GREEN, unfocusedOverWhite);
        double redEndBlack = contrastRatio(VpnBadge.RED, unfocusedEndOverBlack);
        double redWhite = contrastRatio(VpnBadge.RED, unfocusedOverWhite);

        assertTrue("Active VPN capsule vs unfocused pill midpoint over black: " + greenMidBlack,
                greenMidBlack >= MIN_NON_TEXT_CONTRAST);
        assertTrue("Active VPN capsule vs unfocused pill bottom over black: " + greenEndBlack,
                greenEndBlack >= MIN_NON_TEXT_CONTRAST);
        assertTrue("Active VPN capsule vs unfocused pill over white: " + greenWhite,
                greenWhite >= MIN_NON_TEXT_CONTRAST);
        assertTrue("VPN-off capsule vs unfocused pill bottom over black: " + redEndBlack,
                redEndBlack >= MIN_NON_TEXT_CONTRAST);
        assertTrue("VPN-off capsule vs unfocused pill over white: " + redWhite,
                redWhite >= MIN_NON_TEXT_CONTRAST);
    }

    @Test
    public void popupSecondaryTextMeetsWcagAaOverGlassPanel() throws IOException {
        int popupTextSecondary = readColorResource("src/main/res/values/colors.xml", "popup_text_secondary");
        for (int panel : new int[]{GLASS_PANEL_START, GLASS_PANEL_END}) {
            for (int backdrop : new int[]{BLACK, WHITE}) {
                int panelSurface = compositeOver(panel, backdrop);
                int textColor = compositeOver(popupTextSecondary, panelSurface);
                double ratio = contrastRatio(textColor, panelSurface);
                assertTrue("Popup secondary text contrast >= 4.5:1, got " + ratio,
                        ratio >= MIN_TEXT_CONTRAST);
            }
        }
        assertReferencesToken("src/main/res/drawable/pill_text_dim.xml", "@color/popup_text_secondary");
        assertReferencesToken("src/main/res/drawable/pill_text_mid.xml", "@color/popup_text_secondary");
        assertReferencesToken("src/main/res/layout/dialog_card_prompt.xml", "@color/popup_text_secondary");
    }

    private static int readColorResource(String relativePath, String name) throws IOException {
        Path path = Paths.get(relativePath);
        String xml = new String(Files.readAllBytes(path), StandardCharsets.UTF_8);
        Matcher m = Pattern.compile("<color\\s+name=\"" + Pattern.quote(name) + "\">#([0-9A-Fa-f]{8})</color>")
                .matcher(xml);
        assertTrue("Missing ARGB color resource " + name + " in " + relativePath, m.find());
        return (int) Long.parseLong(m.group(1), 16);
    }

    private static void assertReferencesToken(String relativePath, String token) throws IOException {
        String xml = new String(Files.readAllBytes(Paths.get(relativePath)), StandardCharsets.UTF_8);
        assertTrue(relativePath + " must reference " + token, xml.contains(token));
    }

    private static int compositeOver(int fgArgb, int bgRgb) {
        double a = ((fgArgb >>> 24) & 0xFF) / 255.0;
        double fr = (fgArgb >>> 16) & 0xFF;
        double fg = (fgArgb >>> 8) & 0xFF;
        double fb = fgArgb & 0xFF;
        double br = (bgRgb >>> 16) & 0xFF;
        double bg = (bgRgb >>> 8) & 0xFF;
        double bb = bgRgb & 0xFF;
        int r = (int) Math.round(fr * a + br * (1.0 - a));
        int g = (int) Math.round(fg * a + bg * (1.0 - a));
        int b = (int) Math.round(fb * a + bb * (1.0 - a));
        return 0xFF000000 | (r << 16) | (g << 8) | b;
    }

    private static double relativeLuminance(int rgb) {
        double r = linearize(((rgb >>> 16) & 0xFF) / 255.0);
        double g = linearize(((rgb >>> 8) & 0xFF) / 255.0);
        double b = linearize((rgb & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearize(double srgb) {
        return srgb <= 0.04045 ? srgb / 12.92 : Math.pow((srgb + 0.055) / 1.055, 2.4);
    }

    private static double contrastRatio(int colorA, int colorB) {
        double lumA = relativeLuminance(colorA);
        double lumB = relativeLuminance(colorB);
        double lighter = Math.max(lumA, lumB);
        double darker = Math.min(lumA, lumB);
        return (lighter + 0.05) / (darker + 0.05);
    }
}
