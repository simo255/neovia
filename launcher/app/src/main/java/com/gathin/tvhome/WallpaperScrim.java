package com.gathin.tvhome;

/** Shared scrim and dark backdrop tokens that keep header text, pills, and captions readable over wallpapers. */
final class WallpaperScrim {
    /** Top gradient stops behind the header row: 75% black at the top edge, 60% at midpoint, clear by 160dp. */
    static final int[] HEADER_SHADE_COLORS = {0xBF000000, 0x99000000, 0x00000000};
    static final int HEADER_SHADE_HEIGHT_DP = 160;

    static final int GREETING_TEXT_COLOR = 0xC2FFFFFF;
    static final int DATE_TEXT_COLOR = 0xD9FFFFFF;

    static final int PILL_UNFOCUSED_START_COLOR = 0x99121418;
    static final int PILL_UNFOCUSED_END_COLOR = 0x80121418;
    static final int PILL_TEXT_COLOR = 0xFFFFFFFF;

    static final int CAPTION_BG_COLOR = 0x99000000;
    static final int CAPTION_TEXT_COLOR = 0xD9FFFFFF;
    static final int CAPTION_CORNER_RADIUS_DP = 16;
    static final int CAPTION_PAD_HORIZONTAL_DP = 12;
    static final int CAPTION_PAD_VERTICAL_DP = 4;

    private WallpaperScrim() {}

    /** Attach the top gradient scrim whenever a wallpaper is active or appsFirstHome lays out its header. */
    static boolean shouldAttachHeaderShade(boolean wallpaperAvailable, boolean appsFirstHome) {
        return wallpaperAvailable || appsFirstHome;
    }
}
